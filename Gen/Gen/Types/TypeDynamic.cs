using System;
using System.Collections.Generic;

namespace Zeze.Gen.Types
{
    public class TypeDynamic : Type
    {
        internal DynamicDefinition Definition { get; }
        public override string Name => Definition.Name;
        public override string SchemaName => "dynamic";
        public ModuleSpace Space => Definition.Space;
        public string FullName => Definition.FullName;
        public IReadOnlyDictionary<long, Bean> RealBeans => Definition.RealBeans;

        internal TypeDynamic(DynamicDefinition definition, Variable field = null)
        {
            Kind = "dynamic";
            Definition = definition;
            Variable = field;
        }

        public override bool IsImmutable => false;
        public override bool IsJavaPrimitive => false;
        public override bool IsNeedNegativeCheck
        {
            get
            {
                foreach (var v in RealBeans.Values)
                {
                    if (v.IsNeedNegativeCheck)
                        return true;
                }
                return false;
            }
        }

        public override void Accept(Visitor visitor)
        {
            visitor.Visit(this);
        }

        public override Type Compile(ModuleSpace space, string key, string value, Variable var)
        {
            if (!string.IsNullOrEmpty(key) || !string.IsNullOrEmpty(value) || var?.Bean is not Bean owner)
                throw new Exception($"Invalid dynamic reference: {FullName}");
            Definition.Validate(owner, var);
            return new TypeDynamic(Definition, var);
        }

        public override void Depends(HashSet<Type> includes, string parent)
        {
            if (includes.Add(this))
            {
                if (parent != null)
                    parent += ".DynamicBean";
                foreach (var bean in RealBeans.Values)
                    bean.Depends(includes, parent);
            }
        }

        public override void DependsIncludesNoRecursive(HashSet<Type> includes)
        {
            if (includes.Add(this))
            {
                foreach (var bean in RealBeans.Values)
                    bean.DependsIncludesNoRecursive(includes);
            }
        }
    }
}
