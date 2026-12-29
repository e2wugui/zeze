using System.IO;

namespace Zeze.Gen.cxx
{
    public class Maker
    {
        public Project Project { get; }

        public Maker(Project project)
        {
            Project = project;
        }

        string BaseClass(Service s)
        {
            return s.Base.Length > 0 ? s.Base : "Zeze::Net::ToLuaService";
        }

        public void MakeCxx()
        {
            var genDir = Project.GenDir;
            var srcDir = Project.SrcDir;
            if (!Project.DisableDeleteGen)
                Program.AddGenDir(genDir);

            Program.ParallelEach(Project.AllBeans.Values,
                bean => new BeanFormatter(bean).Make(genDir));
            Program.ParallelEach(Project.AllBeanKeys.Values,
                beanKey => new BeanKeyFormatter(beanKey).Make(genDir));
            Program.ParallelEach(Project.AllProtocols.Values, protocol =>
            {
                if (protocol is Rpc rpc)
                    new RpcFormatter(rpc).Make(genDir);
                else
                    new ProtocolFormatter(protocol).Make(genDir);
            });
            Program.ParallelEach(Project.AllOrderDefineModules,
                mod => new ModuleFormatter(Project, mod, genDir, srcDir).Make());
            Program.ParallelEach(Project.Services.Values,
                m => new ServiceFormatter(m, genDir, srcDir).Make());
            new App(Project, genDir, srcDir).Make();
        }

        public void Make()
        {
            var genDir = Project.GenDir;
            var srcDir = Project.SrcDir;
            if (!Project.DisableDeleteGen)
                Program.AddGenDir(genDir);

            {
                using StreamWriter sw = Project.Solution.OpenWriter(genDir, "App.h");
                if (sw != null)
                {
                    sw.WriteLine("// auto-generated");
                    sw.WriteLine();
                    foreach (var m in Project.Services.Values)
                        sw.WriteLine($"#include \"{Project.Solution.Path("/")}/{m.Name}.h\"");
                    sw.WriteLine();
                    sw.WriteLine($"namespace {Project.Solution.Path("::")}");
                    sw.WriteLine($"{{");
                    sw.WriteLine($"    class App");
                    sw.WriteLine($"    {{");
                    sw.WriteLine($"    public:");
                    sw.WriteLine($"        static App& Instance() {{ static App instance; return instance; }}");
                    sw.WriteLine();
                    foreach (var m in Project.Services.Values)
                        sw.WriteLine($"        {Project.Solution.Path("::", m.Name)} {m.Name};");
                    sw.WriteLine($"    }};");
                    sw.WriteLine($"}}");
                }
            }

            foreach (var m in Project.Services.Values)
            {
                new ServiceFormatter(m, genDir, srcDir).Make();
            }
        }
    }
}
