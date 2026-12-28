using System.IO;
using System.Collections.Generic;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    internal sealed class DynamicMapping
    {
        private static readonly HashSet<string> ReservedNames = new()
        {
            "Nullable", // imported annotation
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const",
            "continue", "default", "do", "double", "else", "enum", "extends", "final", "finally", "float",
            "for", "goto", "if", "implements", "import", "instanceof", "int", "interface", "long", "native",
            "new", "package", "private", "protected", "public", "return", "short", "static", "strictfp",
            "super", "switch", "synchronized", "this", "throw", "throws", "transient", "try", "void",
            "volatile", "while", "_", "true", "false", "null", "var", "yield", "record", "sealed", "permits"
        };

        private static TypeDynamic GetType(Type type)
        {
            return type switch
            {
                TypeMap map => map.ValueType as TypeDynamic,
                TypeSortedMap sorted => sorted.ValueType as TypeDynamic,
                TypeCollection coll => coll.ValueType as TypeDynamic,
                TypeGTable grid => grid.ValueType as TypeDynamic,
                _ => type as TypeDynamic
            };
        }

        // 多个项目可以共享同一输出文件，等所有项目确定 Bean/Data 需求后再写入。
        private sealed class Output(Project project, string baseDir, DynamicDefinition type)
        {
            internal readonly DynamicDefinition Definition = type;
            internal readonly string FullName = type.FullName;
            internal bool HasBean;
            internal bool HasData;

            internal void Validate()
            {
                project.WithSolutionName(() => ValidateClass(Definition, HasBean, HasData));
            }

            internal void Emit()
            {
                project.WithSolutionName(() => MakeClass(baseDir, Definition, HasBean, HasData));
            }
        }

        private readonly Dictionary<string, Output> outputs = new(Program.PathComparer);
        private readonly HashSet<string> readOnlyFiles = new(Program.PathComparer);

        internal void Collect(Project project)
        {
            var baseDir = project.JavaCommonDir;
            foreach (var bean in project.AllBeans.Values)
            {
                if (bean.IsRocks)
                    continue;
                if (!bean.OnlyData && !bean.RedirectResult)
                    readOnlyFiles.Add(Path.GetFullPath(bean.Space.GetFullPath(baseDir, bean.Name + "ReadOnly.java")));
                foreach (var field in bean.Variables)
                {
                    var type = GetType(field.VariableType);
                    if (type == null || project.SkipBuiltin(type.FullName))
                        continue;
                    var file = Path.GetFullPath(type.Space.GetFullPath(baseDir, type.Name + ".java"));
                    if (!outputs.TryGetValue(file, out var output))
                        outputs.Add(file, output = new Output(project, baseDir, type.Definition));
                    else if (output.Definition != type.Definition || output.FullName != type.FullName)
                        throw new System.Exception($"Dynamic types {output.FullName} and {type.FullName} both generate {file}");
                    output.HasBean |= !bean.OnlyData;
                    output.HasData |= (Program.isData(bean) || bean.OnlyData) && field.VariableType is not TypeGTable;
                }
            }
        }

        internal void Validate()
        {
            foreach (var (file, output) in outputs)
            {
                if (readOnlyFiles.Contains(file))
                    throw new System.Exception($"Dynamic type {output.FullName} conflicts with ReadOnly output: {file}");
                output.Validate();
            }
        }

        internal void EmitAll()
        {
            foreach (var output in outputs.Values)
                output.Emit();
        }

        private static void ValidateClass(DynamicDefinition type, bool hasBean, bool hasData)
        {
            // CheckValidName already restricts the remaining characters to word characters.
            if (!char.IsLetter(type.Name[0]))
                throw new System.Exception($"Invalid Java dynamic type name: {type.FullName}");
            if (ReservedNames.Contains(type.Name))
                throw new System.Exception($"Reserved Java dynamic type name: {type.FullName}");
            if (hasData && type.Name == "Data")
                throw new System.Exception($"{type.FullName} conflicts with its nested Data class");
            if (type.RealBeans.Count == 0)
            {
                if (string.IsNullOrEmpty(type.GetSpecialTypeIdFromBean))
                    throw new System.Exception($"{type.FullName} requires <GetSpecialTypeIdFromBean> when no candidates are declared");
                if (hasBean && string.IsNullOrEmpty(type.CreateBeanFromSpecialTypeId))
                    throw new System.Exception($"{type.FullName} requires <CreateBeanFromSpecialTypeId> for Bean decoding");
                if (hasData && string.IsNullOrEmpty(type.CreateDataFromSpecialTypeId))
                    throw new System.Exception($"{type.FullName} requires <CreateDataFromSpecialTypeId> for Data decoding");
            }
            var constants = new Dictionary<string, Bean>();
            foreach (var candidate in type.RealBeans.Values)
            {
                if (hasBean && candidate.OnlyData)
                    throw new System.Exception($"{candidate.FullName} is Data-only and cannot be a Bean candidate of {type.FullName}");
                var name = ConstantName(candidate);
                if (!constants.TryAdd(name, candidate))
                    throw new System.Exception($"Duplicate constant in {type.FullName}: {name}: {constants[name].FullName} and {candidate.FullName}");
            }
        }

        private static string ConstantName(Bean bean) => "TYPEID_" + bean.Space.Path("_", bean.Name);

        private static void MakeClass(string baseDir, DynamicDefinition type, bool hasBean, bool hasData)
        {
            JSpecify.GenPackageInfo(type.Space, baseDir);
            using var sw = type.Space.OpenWriter(baseDir, type.Name + ".java");
            // 同一动态类型的引用已合并，文件被占用只能来自其他生成目标（如 Bean 的 ReadOnly 接口）。
            if (sw == null)
                throw new System.Exception($"Dynamic type {type.FullName} conflicts with an existing output: "
                    + type.Space.GetFullPath(baseDir, type.Name + ".java"));
            var name = type.Name;
            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine($"package {type.Space.Path()};");
            sw.WriteLine();
            if ((hasBean && string.IsNullOrEmpty(type.CreateBeanFromSpecialTypeId))
                || (hasData && string.IsNullOrEmpty(type.CreateDataFromSpecialTypeId)))
            {
                sw.WriteLine(JSpecify.NullableImport);
                sw.WriteLine();
            }
            var parent = hasBean ? $" extends Zeze.Transaction.DynamicBean.Typed<{name}>" : "";
            sw.WriteLine($"public final class {name}{parent} {{");
            foreach (var real in type.RealBeans)
                sw.WriteLine($"    public static final long {ConstantName(real.Value)} = {real.Key}L;");
            if (type.RealBeans.Count > 0)
                sw.WriteLine();
            if (hasBean)
            {
                sw.WriteLine($"    public {name}() {{");
                sw.WriteLine("        this(0);");
                sw.WriteLine("    }");
                sw.WriteLine();
                sw.WriteLine($"    public {name}(int variableId) {{");
                sw.WriteLine("        super(variableId);");
                sw.WriteLine("    }");
                sw.WriteLine();
                sw.WriteLine($"    private {name}(int variableId, Zeze.Transaction.Bean value) {{");
                sw.WriteLine("        super(variableId, value);");
                sw.WriteLine("    }");
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine("    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {");
                sw.WriteLine($"        return new {name}(variableId(), value);");
                sw.WriteLine("    }");
                sw.WriteLine();
                Write(sw, "    ", type, isData: false);
                if (hasData)
                {
                    sw.WriteLine();
                    sw.WriteLine("    @Override");
                    sw.WriteLine("    public Data toData() {");
                    sw.WriteLine("        var data = new Data();");
                    sw.WriteLine("        data.assign(this);");
                    sw.WriteLine("        return data;");
                    sw.WriteLine("    }");
                }
            }
            else
                sw.WriteLine($"    private {name}() {{}}");
            if (hasData)
            {
                sw.WriteLine();
                sw.WriteLine("    public static final class Data extends Zeze.Transaction.DynamicData.Typed<Data> {");
                Write(sw, "        ", type, isData: true);
                if (hasBean)
                {
                    sw.WriteLine();
                    sw.WriteLine("        @Override");
                    sw.WriteLine($"        public {name} toBean() {{");
                    sw.WriteLine($"            var bean = new {name}();");
                    sw.WriteLine("            bean.assign(this);");
                    sw.WriteLine("            return bean;");
                    sw.WriteLine("        }");
                }
                sw.WriteLine("    }");
            }
            sw.WriteLine("}");
        }

        private static void Write(StreamWriter sw, string prefix, DynamicDefinition type, bool isData)
        {
            var kind = isData ? "Data" : "Bean";
            var arg = isData ? "_d_" : "_b_";
            var id = isData ? "_typeId_" : "_t_";
            var getId = type.GetSpecialTypeIdFromBean;
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}protected long toTypeId(Zeze.Transaction.{kind} {arg}) {{");
            if (string.IsNullOrEmpty(getId))
            {
                sw.WriteLine($"{prefix}    var {id} = {arg}.typeId();");
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine($"{prefix}    if ({id} == {real.Value.TypeId}L)");
                    sw.WriteLine($"{prefix}        return {real.Key}L; // {real.Value.FullName}");
                }
                sw.WriteLine($"{prefix}    throw new UnsupportedOperationException(\"Unknown Bean! dynamic@{type.FullName}:\" + {id});");
            }
            else
                sw.WriteLine($"{prefix}    return {getId.Replace("::", ".")}({arg});");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();

            var factory = isData ? type.CreateDataFromSpecialTypeId
                                 : type.CreateBeanFromSpecialTypeId;
            // 只有配置生成的工厂对未知编号返回 null。
            var nullable = string.IsNullOrEmpty(factory) ? "@Nullable " : "";
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}protected Zeze.Transaction.{nullable}{kind} to{kind}(long _t_) {{");
            if (string.IsNullOrEmpty(factory))
            {
                foreach (var real in type.RealBeans)
                {
                    var suffix = isData && !real.Value.OnlyData ? ".Data" : "";
                    sw.WriteLine($"{prefix}    if (_t_ == {real.Key}L)");
                    sw.WriteLine($"{prefix}        return new {real.Value.FullName}{suffix}();");
                }
                sw.WriteLine($"{prefix}    return null;");
            }
            else
                sw.WriteLine($"{prefix}    return {factory.Replace("::", ".")}(_t_);");
            sw.WriteLine($"{prefix}}}");
        }
    }
}
