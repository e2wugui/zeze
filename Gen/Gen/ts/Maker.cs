namespace Zeze.Gen.ts
{
    public class Maker
    {
        public Project Project { get;  }

        public Maker(Project project)
        {
            Project = project;
        }

        internal static string ImportPath(ModuleSpace from, string target)
        {
            var path = System.IO.Path.GetRelativePath(from.Path("/"), target).Replace('\\', '/');
            return path.StartsWith("../") ? path : "./" + path;
        }

        public void Make()
        {
            string genDir = Project.GenDir;

            using System.IO.StreamWriter sw = Project.Solution.OpenWriter(genDir, "gen.ts");
            if (sw != null)
            {
                sw.WriteLine("// auto-generated");
                sw.WriteLine("/* eslint-disable camelcase, class-methods-use-this, lines-between-class-members, max-classes-per-file, new-cap, no-bitwise, no-plusplus, no-underscore-dangle, no-unused-vars, no-use-before-define, prettier/prettier */");
                sw.WriteLine($"import {{ Zeze }} from '{ImportPath(Project.Solution, "Zeze/zeze")}';");
                foreach (Types.Bean bean in Project.AllBeans.Values)
                {
                    new BeanFormatter(bean).Make(sw);
                }
                foreach (Types.BeanKey beanKey in Project.AllBeanKeys.Values)
                {
                    new BeanKeyFormatter(beanKey).Make(sw);
                }
                foreach (Protocol protocol in Project.AllProtocols.Values)
                {
                    sw.WriteLine();
                    if (protocol is Rpc rpc)
                        new RpcFormatter(rpc).Make(sw);
                    else
                        new ProtocolFormatter(protocol).Make(sw);
                }
            }
            Program.ParallelEach(Project.AllOrderDefineModules,
                mod => new ModuleFormatter(Project, mod, genDir).Make());
            new App(Project, genDir).Make();
            /*
            foreach (Service ma in Project.Services.Values)
            {
                new ServiceFormatter(ma, genDir, srcDir).Make();
            }
            */
        }
    }
}
