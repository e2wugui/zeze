using System.Collections.Generic;
using System.IO;
using System.Linq;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class Schemas(Project project, string genDir)
    {
        internal static bool ProvidesSchema(Table t) => !t.NoSchema && !t.IsMemory && !t.IsRocks;

        internal static void CheckReservedEnum(string fullName, List<Types.Enum> enums)
        {
            foreach (var e in enums)
                if (e.Name == "SCHEMA")
                    throw new System.Exception($"Enum name SCHEMA is reserved in {fullName}");
        }

        static string ClassRef(ModuleSpace currentSpace, ModuleSpace targetSpace, string targetName)
        {
            if (targetSpace == currentSpace && targetName != "Data")
                return $"{targetName}.class";
            return $"{targetSpace.Path(".", targetName)}.class";
        }

        internal static void WriteBeanSchema(StreamWriter sw, Bean bean)
        {
            if (bean.IsRocks || bean.RedirectResult)
                return;
            string head;
            if (bean.OnlyData)
                head = $"Zeze.Metadata.Schema.dataBean({bean.Name}.class, TYPEID, {bean.Name}::new)";
            else
            {
                head = $"Zeze.Metadata.Schema.bean({bean.Name}.class, TYPEID, {bean.Name}::new)";
                if (Program.isData(bean))
                    head += ".data(Data.class, Data::new)";
            }
            WriteBuilderFields(sw, head, bean.Space, bean.Variables);
        }

        internal static void WriteBeanKeySchema(StreamWriter sw, BeanKey beanKey)
        {
            WriteBuilderFields(sw, $"Zeze.Metadata.Schema.key({beanKey.Name}.class)", beanKey.Space, beanKey.Variables);
        }

        static void WriteBuilderFields(StreamWriter sw, string head, ModuleSpace space, List<Variable> vars)
        {
            if (vars.Count == 0)
            {
                sw.WriteLine($"    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = {head}.build();");
                sw.WriteLine();
                return;
            }
            sw.WriteLine($"    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = {head}");
            foreach (var v in vars)
                sw.WriteLine($"            {FormatFieldCall(v, space)}");
            sw.WriteLine("            .build();");
            sw.WriteLine();
        }

        internal static void WriteDynamicSchema(StreamWriter sw, DynamicDefinition d)
        {
            d.CollectKinds();
            var factory = (d.HasBean, d.HasData) switch
            {
                (true, false) => "dynamicBeanOnly",
                (false, true) => "dynamicDataOnly",
                (true, true) => "dynamicBeanData",
                _ => throw new System.InvalidOperationException($"No dynamic owner for {d.FullName}")
            };
            var head = $"Zeze.Metadata.Schema.{factory}(\"{d.FullName}\")";
            if (d.Extensible)
                head += ".extensible()";
            if (d.RealBeans.Count == 0)
            {
                sw.WriteLine($"    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = {head}.build();");
                sw.WriteLine();
                return;
            }
            sw.WriteLine($"    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = {head}");
            foreach (var pair in d.RealBeans)
                sw.WriteLine($"            .candidate({pair.Key}L, {ClassRef(d.Space, pair.Value.Space, pair.Value.Name)})");
            sw.WriteLine("            .build();");
            sw.WriteLine();
        }

        internal static void WriteTableSchema(StreamWriter sw, Table table)
        {
            var version = table.Version == 0 ? "" : $", {table.Version}";
            var b = (Bean)table.ValueType;
            sw.WriteLine($"    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table({Arg(table.KeyType, table.Space)}, {ClassRef(table.Space, b.Space, b.Name)}{version});");
            sw.WriteLine();
        }

        static string Arg(Types.Type type, ModuleSpace space) => type switch
        {
            External or ExternalBeanKey => $"\"{Variable.GetTypeFullName(type)}\"",
            Bean b => ClassRef(space, b.Space, b.Name),
            BeanKey k => ClassRef(space, k.Space, k.Name),
            TypeDynamic d => ClassRef(space, d.Space, d.Name),
            _ => $"\"{Variable.GetTypeFullName(type)}\""
        };

        static string FormatFieldCall(Variable v, ModuleSpace space)
        {
            var type = v.VariableType;
            var name = Variable.GetTypeFullName(type);
            return type switch
            {
                External or ExternalBeanKey => $".field({v.Id}, \"{v.Name}\", \"{name}\")",
                Bean b => $".field({v.Id}, \"{v.Name}\", {ClassRef(space, b.Space, b.Name)})",
                BeanKey k => $".field({v.Id}, \"{v.Name}\", {ClassRef(space, k.Space, k.Name)})",
                TypeDynamic d => $".field({v.Id}, \"{v.Name}\", {ClassRef(space, d.Space, d.Name)})",
                TypeArray a => $".array({v.Id}, \"{v.Name}\", {Arg(a.ValueType, space)})",
                TypeList l => $".list({v.Id}, \"{v.Name}\", {Arg(l.ValueType, space)})",
                TypeSet s => $".set({v.Id}, \"{v.Name}\", {Arg(s.ValueType, space)})",
                TypeMap m => $".map({v.Id}, \"{v.Name}\", {Arg(m.KeyType, space)}, {Arg(m.ValueType, space)})",
                TypeSortedMap m => $".sortedMap({v.Id}, \"{v.Name}\", {Arg(m.KeyType, space)}, {Arg(m.ValueType, space)})",
                TypeGTable g => $".gtable({v.Id}, \"{v.Name}\", {Arg(g.RowKeyType, space)}, {Arg(g.ColKeyType, space)}, {Arg(g.ValueType, space)})",
                TypeCollection c => throw new System.Exception($"Unsupported collection type {c.GetType().Name} in {space.Path()}.{v.Name}"),
                _ => $".field({v.Id}, \"{v.Name}\", \"{name}\")"
            };
        }

        internal static void WriteModuleSchema(StreamWriter sw, Project project, IEnumerable<Module> modules,
                                               bool includeSolution = false)
        {
            var spaces = modules.Cast<ModuleSpace>();
            WriteExtensions(sw, includeSolution ? spaces.Append(project.Solution) : spaces);
        }

        static void WriteExtensions(StreamWriter sw, IEnumerable<ModuleSpace> spaces)
        {
            const string head = "    public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module()";
            var extensions = spaces.SelectMany(space => space.Extensions).ToList();
            if (extensions.Count == 0)
            {
                sw.WriteLine(head + ".build();");
                return;
            }
            sw.WriteLine(head);
            foreach (var extension in extensions)
            {
                var candidates = string.Join(", ", extension.Beans.Select(bean => bean.FullName + ".class"));
                sw.WriteLine($"            .extend({extension.Target.FullName}.class, {candidates})");
            }
            sw.WriteLine("            .build();");
        }

        public void Make()
        {
            JSpecify.GenPackageInfo(project.Solution, genDir);
            using var sw = project.Solution.OpenWriter(genDir, "Schemas.java");
            if (sw == null)
                return;
            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + project.Solution.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("public final class Schemas extends Zeze.Metadata.SchemaBuilder {");
            if (project.Extensions.Count != 0)
            {
                var sources = project.AllOrderDefineModules.Where(m => m.Extensions.Count != 0)
                    .Select(m => m.Path() + ".AbstractModule.class").ToList();
                if (project.Solution.Extensions.Count != 0)
                {
                    WriteExtensions(sw, new ModuleSpace[] { project.Solution });
                    sources.Insert(0, "Schemas.class");
                }
                sw.WriteLine("    public Schemas() {");
                sw.WriteLine($"        super(Zeze.Metadata.Schema.extensionsOf({string.Join(", ", sources)}));");
                sw.WriteLine("    }");
            }
            sw.WriteLine("}");
        }
    }
}
