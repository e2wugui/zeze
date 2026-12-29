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

        public void WriteDefine(StreamWriter sw)
        {
            var className = bean.OnlyData ? bean.Name : bean.Name + ".Data";
            sw.WriteLine("    public static final long TYPEID = " + bean.TypeId + "L;");
            sw.WriteLine();
            if (Program.isOnlyData(bean) && !bean.IsRocks && !bean.RedirectResult)
            {
                java.Schemas.CheckReservedEnum(bean.FullName, bean.Enums);
                java.Schemas.WriteBeanSchema(sw, bean);
            }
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
            foreach (Variable v in bean.Variables)
            {
                Type vt = v.VariableType;
                string final = vt is TypeDynamic ? "final " : "";

                sw.WriteLine($"    private {final}{TypeName.GetName(vt)} {v.NamePrivate};{v.Comment}");
            }
            if (bean.Variables.Count > 0)
                sw.WriteLine();

            Property.Make(bean, sw, "    ");
            Construct.Make(bean, sw, "    ");
            java.Reset.Make(bean, sw, "    ", true);
            java.Assign.MakeData(bean, sw, "    ");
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
