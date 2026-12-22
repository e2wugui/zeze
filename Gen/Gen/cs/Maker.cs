using System.Collections.Generic;
using Zeze.Gen.Types;

namespace Zeze.Gen.cs
{
    public class Maker
    {
        public Project Project { get; }

        public Maker(Project project)
        {
            Project = project;
        }

        public void Make()
        {
            var genCommonDir = string.IsNullOrEmpty(Project.CommonDir) ? Project.GenDir : Project.CommonDir;
            var genDir = Project.GenDir;
            var srcDir = Project.SrcDir;
            if (!Project.DisableDeleteGen)
                Program.AddGenDir(genDir);

            Program.ParallelEach(Project.AllBeans.Values,
                bean => new BeanFormatter(bean).Make(genCommonDir));
            Program.ParallelEach(Project.AllBeanKeys.Values,
                beanKey => new BeanKeyFormatter(beanKey).Make(genCommonDir));
            Program.ParallelEach(Project.AllProtocols.Values, protocol =>
            {
                if (protocol is Rpc rpc)
                    new RpcFormatter(rpc).Make(genCommonDir);
                else
                    new ProtocolFormatter(protocol).Make(genCommonDir);
            });
            Program.ParallelEach(Project.AllOrderDefineModules,
                mod => new ModuleFormatter(Project, mod, genDir, srcDir).Make());
            // 收集需要生成类映射的Bean（mod.MappingClassBeans 已在 Compile 期填好、此处只读，串行收集即可）
            var MappingClassBeans = new HashSet<Bean>();
            foreach (Module mod in Project.AllOrderDefineModules)
            {
                foreach (var bean in mod.MappingClassBeans)
                    MappingClassBeans.Add(bean);
            }
            Program.ParallelEach(Project.Services.Values,
                ma => new ServiceFormatter(ma, genDir, srcDir).Make());
            Program.ParallelEach(Project.AllTables.Values, table =>
            {
                if (Project.GenTables.Contains(table.Gen))
                    new TableFormatter(table, genCommonDir).Make();
            });
            new Schemas(Project, genDir).Make();

            new App(Project, genDir, srcDir).Make();

            if (Project.MappingClass)
            {
                Program.ParallelEach(MappingClassBeans,
                    bean => new MappingClass(genDir, srcDir, bean).Make());
            }
        }

        public void MakeConfCsNet()
        {
            var genCommonDir = string.IsNullOrEmpty(Project.CommonDir) ? Project.GenDir : Project.CommonDir;
            var genDir = Project.GenDir;
            var srcDir = Project.SrcDir;
            if (!Project.DisableDeleteGen)
                Program.AddGenDir(genDir);

            // 不生成table
            var savedGenTables = Project.GenTables;
            Project.GenTables = new();

            Program.ParallelEach(Project.AllBeans.Values,
                bean => new confcs.BeanFormatter(Project, bean, applyDelta: true).Make(genCommonDir));
            Program.ParallelEach(Project.AllBeanKeys.Values,
                beanKey => new BeanKeyFormatter(beanKey).Make(genCommonDir));

            Program.ParallelEach(Project.AllProtocols.Values, protocol =>
            {
                if (protocol is Rpc rpc)
                    new RpcFormatter(rpc).Make(genCommonDir, true);
                else
                    new ProtocolFormatter(protocol).Make(genCommonDir, true);
            });
            Program.ParallelEach(Project.AllOrderDefineModules,
                mod => new ModuleFormatter(Project, mod, genDir, srcDir).Make());
            Program.ParallelEach(Project.Services.Values,
                ma => new ServiceFormatter(ma, genDir, srcDir).Make());
            new App(Project, genDir, srcDir, true).Make(true);

            Project.GenTables = savedGenTables;
        }
    }
}
