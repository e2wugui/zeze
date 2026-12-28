using System;
using System.Collections.Generic;
using System.Xml;

namespace Zeze.Gen.Types
{
    internal sealed class DynamicDefinition
    {
        internal string Name { get; }
        internal ModuleSpace Space { get; }
        internal string FullName => Space.Path(".", Name);
        internal string GetSpecialTypeIdFromBean { get; }
        internal string CreateBeanFromSpecialTypeId { get; }
        internal string CreateDataFromSpecialTypeId { get; }

        private readonly HashSet<string> candidates = new();
        private readonly SortedDictionary<long, Bean> realBeans = new();
        internal IReadOnlyDictionary<long, Bean> RealBeans => realBeans;
        private bool resolved;
        private Bean invalidNormal;
        private Bean invalidRocks;

        internal DynamicDefinition(ModuleSpace space, XmlElement self)
        {
            Space = space;
            Name = self.GetAttribute("name").Trim();
            Program.CheckValidName(Name, space.Path());
            // 内置类型按短名优先解析，不能让同名定义在字段引用时被悄悄忽略。
            if (Name == "dynamic" || Type.Types.ContainsKey(Name))
                throw new Exception("Reserved dynamic type name: " + FullName);
            Type.Add(space, new TypeDynamic(this));
            Program.AddNamedObject(FullName, this);
            space.Dynamics.Add(this);
            if (self.HasAttribute("base"))
                throw new Exception($"dynamic.base is no longer supported at {FullName}. List candidates explicitly with <value bean=\"...\"/>.");
            foreach (XmlNode node in self.ChildNodes)
            {
                if (node is not XmlElement e)
                    continue;
                switch (e.Name)
                {
                    case "value":
                        var candidate = e.GetAttribute("bean").Trim();
                        if (candidate.Length == 0 || !candidates.Add(candidate))
                            throw new Exception($"Invalid or duplicate candidate '{candidate}' in {FullName}");
                        break;
                    case "GetSpecialTypeIdFromBean":
                        GetSpecialTypeIdFromBean = ReadFactory(e, GetSpecialTypeIdFromBean);
                        break;
                    case "CreateBeanFromSpecialTypeId":
                        CreateBeanFromSpecialTypeId = ReadFactory(e, CreateBeanFromSpecialTypeId);
                        break;
                    case "CreateDataFromSpecialTypeId":
                        CreateDataFromSpecialTypeId = ReadFactory(e, CreateDataFromSpecialTypeId);
                        break;
                    default:
                        throw new Exception($"Unexpected <{e.Name}> in {FullName}");
                }
            }
        }

        private string ReadFactory(XmlElement element, string previous)
        {
            var target = element.GetAttribute("value").Trim();
            if (previous != null || target.Length == 0)
                throw new Exception($"Invalid or duplicate <{element.Name}> in {FullName}");
            return target;
        }

        internal void Resolve()
        {
            if (resolved)
                return;
            int specialCount = 0;
            var seen = new HashSet<Bean>();
            foreach (var candidate in candidates)
            {
                var parts = candidate.Split(':');
                if (parts.Length > 2 || Type.Compile(Space, parts[0]) is not Bean bean)
                    throw new Exception($"Invalid dynamic candidate '{candidate}' in {FullName}");
                long id = bean.TypeId;
                if (parts.Length == 2)
                {
                    specialCount++;
                    if (!long.TryParse(parts[1], out id) || id <= 0)
                        throw new Exception($"Invalid special type id in {FullName}: {candidate}");
                }
                if (!seen.Add(bean) || !realBeans.TryAdd(id, bean))
                    throw new Exception($"Duplicate dynamic bean or id in {FullName}: {candidate}");
                if (!bean.IsNormalBean)
                    invalidNormal ??= bean;
                if (!bean.IsRocks || bean.TypeId == 0)
                    invalidRocks ??= bean;
            }
            if (specialCount != 0 && specialCount != RealBeans.Count)
                throw new Exception($"Specify ids for all or none of the candidates in {FullName}");
            resolved = true;
        }

        internal void Validate(Bean owner, Variable field)
        {
            Resolve();
            var invalid = owner.IsRocks ? invalidRocks : invalidNormal;
            if (invalid != null)
                throw new Exception($"Invalid dynamic candidate {invalid.FullName} for {owner.FullName}.{field.Name}");
        }
    }
}
