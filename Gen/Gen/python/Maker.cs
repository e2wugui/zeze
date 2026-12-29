using System.IO;
using System.Linq;

namespace Zeze.Gen.python
{
    public class Maker
    {
        public Project Project { get; }

        internal string GeneratedImports { get; }

        public Maker(Project project)
        {
            Project = project;
            // Generated types use fully qualified names, including those from imported solutions.
            var roots = project.AllBeans.Values.Select(b => b.Space.Solution.RootName)
                .Concat(project.AllBeanKeys.Values.Select(b => b.Space.Solution.RootName))
                .Concat(project.AllProtocols.Values.Select(p => p.Space.Solution.RootName))
                .Concat(project.AllOrderDefineModules.Select(m => m.Solution.RootName))
                .Prepend(project.Solution.RootName).Distinct();
            GeneratedImports = string.Join(System.Environment.NewLine, roots.Select(root => $"import gen.{root} as {root}"));
        }

        // A dotted import binds the root package, so full names remain valid Python expressions.
        internal static string SourceImport(Solution solution) => solution.Name.Contains('.')
            ? $"import {solution.Name}" : $"import {solution.Name} as {solution.Name}";

        public static string toPythonComment(string s, string prefix = "")
        {
            s = s.Trim();
            if (s.StartsWith("//"))
                s = "#" + s[2..];
            if (s.StartsWith("/*") && s.EndsWith("*/"))
                s = "\"\"\"" + s.Substring(2, s.Length - 4) + "\"\"\"";
            s = s.Replace("\r", "").Replace("\t", "    ");
            return string.IsNullOrEmpty(prefix) ? s : prefix + s.Replace("\n", "\n" + prefix);
        }

        public void Make()
        {
            var genCommonDir = string.IsNullOrEmpty(Project.CommonDir) ? Project.GenDir : Project.CommonDir;
            var genDir = Project.GenDir;
            var srcDir = Project.SrcDir;
            if (!Project.DisableDeleteGen)
                Program.AddGenDir(genDir);

            // gen common
            Program.ParallelEach(Project.AllBeans.Values,
                bean => new BeanFormatter(bean).Make(genCommonDir, this));
            Program.ParallelEach(Project.AllBeanKeys.Values,
                beanKey => new BeanKeyFormatter(beanKey).Make(genCommonDir, this));
            Program.ParallelEach(Project.AllProtocols.Values, protocol =>
            {
                if (protocol is Rpc rpc)
                    new RpcFormatter(rpc).Make(genCommonDir, this);
                else
                    new ProtocolFormatter(protocol).Make(genCommonDir, this);
            });
            new App(Project, genCommonDir).Make();

            // gen project
            Program.ParallelEach(Project.AllOrderDefineModules,
                module => new ModuleFormatter(this, module, genDir, srcDir).Make());
            Program.ParallelEach(Project.Services.Values,
                service => new ServiceFormatter(service, srcDir).Make());

            // Include AbstractModule.py even on the first run in an empty directory.
            Program.FlushOutputs();
            GenInit(genCommonDir);
        }

        public void GenInit(string baseDir)
        {
            {
                using StreamWriter sw = Program.OpenStreamWriter(Path.Combine(baseDir, "__init__.py"));
                if (sw == null)
                    return;
                foreach (var path in Directory.GetDirectories(baseDir))
                {
                    var s = path.Replace('\\', '/');
                    var p = s.LastIndexOf('/');
                    if (p >= 0)
                        s = s[(p + 1)..];
                    if (s.StartsWith("_"))
                        continue;
                    sw.WriteLine($"from . import {s.Replace('/', '.')}");
                }
                foreach (var file in Directory.GetFiles(baseDir))
                {
                    if (!file.EndsWith(".py"))
                        continue;
                    var s = file[..^3].Replace('\\', '/');
                    var p = s.LastIndexOf('/');
                    if (p >= 0)
                        s = s[(p + 1)..];
                    if (s.StartsWith("_"))
                        continue;
                    sw.WriteLine($"from .{s} import {s}");
                }
            }
            foreach (var path in Directory.GetDirectories(baseDir))
                GenInit(path);
        }
    }
}
