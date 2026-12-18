using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.javadata
{
    public class BeanFormatter
    {
        readonly Bean bean;

        public BeanFormatter(Bean bean)
        {
            this.bean = bean;
        }

        public void Make(StreamWriter sw, string className)
        {
            if (bean.Comment.Length > 0)
                sw.WriteLine(bean.Comment);
            var static0 = bean.OnlyData ? "" : "static ";
            var final = bean.Extendable ? "" : "final ";
            if (bean.OnlyData)
            {
                var extraSuppress1 = bean.GenEquals ? "" : "\"EqualsAndHashcode\", ";
                var extraSuppress2 = bean.Interface == "" ? "" : ", \"override\"";
                sw.WriteLine($"@SuppressWarnings({{{extraSuppress1}\"ConstantConditions\", \"ConstantValue\", \"ForLoopReplaceableByForEach\", \"RedundantIfStatement\", \"RedundantSuppression\", \"UnusedAssignment\"{extraSuppress2}}})");
            }
            else
                sw.WriteLine("@SuppressWarnings(\"ForLoopReplaceableByForEach\")");
            var extraInterface = bean.Interface == "" ? "" : " implements " + bean.Interface;
            sw.WriteLine($"public {static0}{final}class {className} extends Zeze.Transaction.Data{extraInterface} {{");
            WriteDefine(sw);
            sw.WriteLine("}");
        }

        private void GenDynamicDataClass(StreamWriter sw, string prefix, Variable var, TypeDynamic type)
        {
            sw.WriteLine();
            sw.WriteLine($"{prefix}public static final class DynamicData_{var.Name} extends Zeze.Transaction.DynamicData {{");
            prefix += "    ";
            var hasConst = false;
            if (var.VariableType is TypeDynamic)
            {
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine($"{prefix}public static final long DynamicTypeId_{var.NameUpper1}_{real.Value.Space.Path("_", real.Value.Name)} = {real.Key}L;");
                    hasConst = true;
                }
            }
            if (hasConst)
                sw.WriteLine();
            sw.WriteLine($"{prefix}static {{");
            sw.WriteLine($"{prefix}    registerJsonParser(DynamicData_{var.Name}.class);");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
            java.DynamicMapping.Write(sw, prefix, type, isData: true);
            sw.WriteLine();
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public DynamicData_{var.Name} copy() {{");
            sw.WriteLine($"{prefix}    return (DynamicData_{var.Name})super.copy();");
            sw.WriteLine($"{prefix}}}");
            if (!bean.OnlyData)
            {
                sw.WriteLine();
                sw.WriteLine($"{prefix}@Override");
                sw.WriteLine($"{prefix}public {bean.FullName}.DynamicBean_{var.Name} toBean() {{");
                sw.WriteLine($"{prefix}    var _b_ = new {bean.FullName}.DynamicBean_{var.Name}();");
                sw.WriteLine($"{prefix}    _b_.assign(this);");
                sw.WriteLine($"{prefix}    return _b_;");
                sw.WriteLine($"{prefix}}}");
            }
            sw.WriteLine($"{prefix[..^4]}}}");
            sw.WriteLine();
        }

        public void WriteDefine(StreamWriter sw)
        {
            var className = bean.OnlyData ? bean.Name : bean.Name + ".Data";
            sw.WriteLine("    public static final long TYPEID = " + bean.TypeId + "L;");
            sw.WriteLine();
            // declare enums
            foreach (Enum e in bean.Enums)
            {
                sw.WriteLine($"    public static final {TypeName.GetName(Type.Compile(e.Type))} " + e.Name + " = " + e.Value + ";" + e.Comment);
            }
            if (bean.Enums.Count > 0)
            {
                sw.WriteLine();
            }

            // declare variables
            bool addBlankLine = false;
            foreach (Variable v in bean.Variables)
            {
                Type vt = v.VariableType;
                string final = vt is TypeDynamic ? "final " : "";

                sw.WriteLine($"    private {final}{TypeName.GetName(vt)} {v.NamePrivate};{v.Comment}");

                var dynamicType = java.DynamicMapping.GetType(vt, isData: true);
                if (dynamicType != null)
                    GenDynamicDataClass(sw, "    ", v, dynamicType);
                addBlankLine = dynamicType == null;
            }
            if (addBlankLine)
                sw.WriteLine();

            Property.Make(bean, sw, "    ");
            Construct.Make(bean, sw, "    ");
            java.Reset.Make(bean, sw, "    ", true, false);
            Assign.Make(bean, sw, "    ");
            // Copy
            sw.WriteLine("    @Override");
            sw.WriteLine("    public " + className + " copy() {");
            sw.WriteLine("        var _c_ = new " + className + "();");
            sw.WriteLine("        _c_.assign(this);");
            sw.WriteLine("        return _c_;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine($"    public static void swap({className} _a_, {className} _b_) {{");
            sw.WriteLine($"        var _s_ = _a_.copy();");
            sw.WriteLine("        _a_.assign(_b_);");
            sw.WriteLine("        _b_.assign(_s_);");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public long typeId() {");
            sw.WriteLine("        return TYPEID;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine($"    public {className} clone() {{");
            sw.WriteLine($"        return ({className})super.clone();");
            sw.WriteLine("    }");
            sw.WriteLine();
            java.Tostring.Make(bean, sw, "    ", true);
            Encode.Make(bean, sw, "    ");
            Decode.Make(bean, sw, "    ");
            java.Equal.Make(bean, sw, "    ", !bean.OnlyData);
            if (bean.GenEquals)
                java.HashCode.Make(bean, sw, "    ", true);
            //NegativeCheck.Make(bean, sw, "    ");
        }
    }
}
