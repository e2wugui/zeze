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

        internal static TypeDynamic GetType(Type type)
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
            if (!type.Extensible && type.RealBeans.Count == 0)
                throw new System.Exception($"Empty dynamic {type.FullName} must be extensible");
            var constants = new Dictionary<string, Bean>();
            foreach (var candidate in type.RealBeans.Values)
            {
                if (hasBean && candidate.OnlyData)
                    throw new System.Exception($"{candidate.FullName} is Data-only and cannot be a Bean candidate of {type.FullName}");
                if (type.Extensible)
                    continue;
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
            var parent = hasBean ? $" extends Zeze.Transaction.DynamicBean.Typed<{name}>" : "";
            sw.WriteLine($"public final class {name}{parent} {{");
            Schemas.WriteDynamicSchema(sw, type);
            sw.WriteLine("    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);");
            sw.WriteLine();
            if (!type.Extensible)
            {
                foreach (var real in type.RealBeans)
                    sw.WriteLine($"    public static final long {ConstantName(real.Value)} = {real.Key}L;");
                sw.WriteLine();
            }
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
                Write(sw, "    ", type);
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
                Write(sw, "        ", type);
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

        private static void Write(StreamWriter sw, string prefix, DynamicDefinition type)
        {
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}protected Zeze.Metadata.DynamicRegistry registry() {{");
            sw.WriteLine($"{prefix}    return REGISTRY;");
            sw.WriteLine($"{prefix}}}");
        }
    }
}
