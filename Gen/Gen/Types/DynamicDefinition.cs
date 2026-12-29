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
        internal bool HasBean { get; private set; }
        internal bool HasData { get; private set; }
        private readonly HashSet<Bean> owners = new();

        internal void CollectKinds()
        {
            foreach (var owner in owners)
            {
                HasBean |= !owner.OnlyData;
                HasData |= owner.OnlyData || Program.isData(owner);
            }
        }

        internal bool Extensible { get; }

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
            Extensible = self.HasAttribute("extensible") && XmlConvert.ToBoolean(self.GetAttribute("extensible"));
            if (self.HasAttribute("preserveUnknown"))
                throw new Exception($"Remove preserveUnknown at {FullName}. Open Java dynamics always retain unknown values, including previously explicit false. Closed dynamics reject them.");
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
                    default:
                        throw new Exception($"Unexpected <{e.Name}> in {FullName}");
                }
            }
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
                if (Extensible && id == 0)
                    throw new Exception($"Reserved typeId 0 in {FullName}: {candidate}");
                if (!seen.Add(bean) || !realBeans.TryAdd(id, bean))
                    throw new Exception($"Duplicate dynamic bean or id in {FullName}: {candidate}");
                if (!bean.IsNormalBean)
                    invalidNormal ??= bean;
                if (!bean.IsRocks || bean.TypeId == 0)
                    invalidRocks ??= bean;
            }
            if (Extensible && specialCount != 0)
                throw new Exception($"Extensible dynamic requires natural Bean type IDs: {FullName}");
            if (specialCount != 0 && specialCount != RealBeans.Count)
                throw new Exception($"Specify ids for all or none of the candidates in {FullName}");
            resolved = true;
        }

        internal void Validate(Bean owner, Variable field)
        {
            owners.Add(owner);
            Resolve();
            if (Extensible && owner.IsRocks)
                throw new Exception($"Rocks dynamic cannot be extensible: {FullName}");
            var invalid = owner.IsRocks ? invalidRocks : invalidNormal;
            if (invalid != null)
                throw new Exception($"Invalid dynamic candidate {invalid.FullName} for {owner.FullName}.{field.Name}");
        }
    }
    internal sealed class DynamicExtension
    {
        private readonly ModuleSpace space;
        private readonly XmlElement xml;
        internal DynamicDefinition Target { get; private set; }
        internal List<Bean> Beans { get; } = new();

        internal DynamicExtension(ModuleSpace space, XmlElement xml)
        {
            this.space = space;
            this.xml = xml;
            space.Extensions.Add(this);
        }

        internal void Resolve()
        {
            var name = xml.GetAttribute("ref").Trim();
            Target = Program.GetNamedObject<DynamicDefinition>(Program.IsFullName(name) ? name : space.Path(".", name));
            if (!Target.Extensible)
                throw new Exception($"Cannot extend closed dynamic {Target.FullName}");
            foreach (XmlNode node in xml.ChildNodes)
            {
                if (node is not XmlElement e)
                    continue;
                if (e.Name != "value" || Type.Compile(space, e.GetAttribute("bean").Trim()) is not Bean bean
                    || !bean.IsNormalBean || bean.TypeId == 0)
                    throw new Exception($"Invalid extension of {Target.FullName}: {e.OuterXml}");
                Beans.Add(bean);
            }
            if (Beans.Count == 0)
                throw new Exception($"Empty extension of {Target.FullName}");
        }
    }
}
