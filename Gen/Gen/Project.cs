using System;
using System.Collections.Generic;
using System.IO;
using System.Xml;
using Zeze.Gen.Types;

namespace Zeze.Gen
{
    public class Project
    {
        public string Name { get; }
        public Solution Solution { get; }
        public string Platform { get; private set; }
        // << 新增路径配置参数
        public string GenDir { get; }
        public string SrcDir { get; }
        public bool DisableDeleteGen { get; private set; }
        public string CommonDir { get; private set; }
        public string PackagePath { get; }
        // 新增路径配置参数 >>

        public HashSet<string> GenTables { get; set; } = new HashSet<string>();
        public SortedDictionary<string, Service> Services { get; } = new SortedDictionary<string, Service>();
        public bool EnableBase { get; private set; }
        public bool ClientScript { get; private set; }

        // setup when compile
        public List<Module> Modules { get; private set; }

        private XmlElement Self;
        private XmlElement ModuleStartSelf;

        public string BuiltinNG { get; set; }
        public bool BuiltinNotGen => BuiltinNG.Equals("true");

        public string ComponentPresentModuleFullName { get; private set; }
        public string IncludeAllModules { get; } = "false";
        public string MacroEditor { get; private set; }
        public static Project MakingInstance { get; set; }
        public string SolutionName { get; set; }
        public bool MappingClass { get; set; }
        public bool IsUnity { get; private set; }
        public bool NoRecursiveModule { get; }
        public bool RelationalMapping { get; private set; }
        public string LuaUtilDir { get; set; }

        public List<Module> GetAllOrderdRefModules()
        {
            HashSet<Module> unique = new HashSet<Module>();
            List<Module> modules = new List<Module>();
            foreach (Module m in Modules)
            {
                m.Depends(unique, modules, NoRecursiveModule);
            }
            foreach (Service service in Services.Values)
            {
                foreach (Module m in service.Modules)
                {
                    m.Depends(unique, modules, NoRecursiveModule);
                }
            }
            return modules;
        }

        public List<Module> GetSolutionAllModules()
        {
            HashSet<Module> unique = new HashSet<Module>();
            List<Module> modules = new List<Module>();
            foreach (var m in Solution.Modules.Values)
            {
                m.Depends(unique, modules, false);
            }
            return modules;
        }

        public Project(Solution solution, XmlElement self)
        {
            Solution = solution;

            Name = self.GetAttribute("name").Trim();
            Program.CheckReserveName(Name, solution.Name);
            Platform = self.GetAttribute("platform").Trim();
            ComponentPresentModuleFullName = self.GetAttribute("PresentModuleFullName");

            GenDir = self.GetAttribute("GenDir").Trim();
            SrcDir = self.GetAttribute("SrcDir").Trim();
            DisableDeleteGen = self.GetAttribute("DisableDeleteGen").Trim().Equals("true");
            CommonDir = self.GetAttribute("CommonDir").Trim();
            PackagePath = self.GetAttribute("PackagePath").Trim();
            if (string.IsNullOrEmpty(GenDir) || string.IsNullOrEmpty(SrcDir))
                throw new Exception($"project:{Name} Config Need: GenDir & SrcDir.");

            BuiltinNG = self.GetAttribute("BuiltinNG");
            foreach (string target in self.GetAttribute("GenTables").Split(','))
                GenTables.Add(target);
            IncludeAllModules = self.GetAttribute("IncludeAllModules");
            MacroEditor = self.GetAttribute("MacroEditor");
            SolutionName = self.GetAttribute("SolutionName");
            MappingClass = self.GetAttribute("MappingClass").Equals("true");
            IsUnity = self.GetAttribute("IsUnity").Equals("true");
            EnableBase = self.GetAttribute("EnableBase").Equals("true");
            NoRecursiveModule = self.GetAttribute("NoRecursiveModule").Equals("true");
            //Program.AddNamedObject(FullName, this);
            ClientScript = self.GetAttribute("ClientScript").Equals("true");
            RelationalMapping = self.GetAttribute("RelationalMapping").Equals("true");
            LuaUtilDir = self.GetAttribute("LuaUtilDir").Trim();
            if (LuaUtilDir.Length == 0)
                LuaUtilDir = "common";
            Self = self; // 保存，在编译的时候使用。

            if (Solution.Projects.ContainsKey(Name))
                throw new Exception("duplicate project name: " + Name);
            Solution.Projects.Add(Path.Combine(PackagePath, Name), this);

            XmlNodeList childNodes = self.ChildNodes;
            foreach (XmlNode node in childNodes)
            {
                if (XmlNodeType.Element != node.NodeType)
                    continue;

                XmlElement e = (XmlElement)node;
                switch (e.Name)
                {
                    case "module":
                        // ref 对象在编译的时候查找和设置。将保存在 Modules 中。
                        break;
                    case "service":
                        new Service(this, e);
                        break;
                    case "ModuleStartOrder":
                        ModuleStartSelf = e;
                        break;
                    case "bean":
                    case "beankey":
                        // Make 的时候解析。
                        break;
                    case "FollowerApplyTables":
                        Console.Error.WriteLine("FollowerApplyTables is obsolete. Declare required beans with <bean ref=.../>.");
                        break;
                    default:
                        throw new Exception("unknown element name: " + e.Name);
                }
            }
        }

        public List<Module> ModuleStartOrder { get; private set; } = new List<Module>();

        public void Compile()
        {
            {
                ICollection<string> refs = Program.Refs(Self, "module");
                List<string> refFulNames = Program.ToFullNameIfNot(Solution.Name, refs);
                for (int i = 0; i < refFulNames.Count; ++i)
                    refFulNames[i] = Program.FullModuleNameToFullClassName(refFulNames[i]);

                Modules = Program.CompileModuleRef(refFulNames, $"Project={Name} module ref ");
            }
            if (ModuleStartSelf != null)
            {
                var refs = Program.Refs(ModuleStartSelf, "start", "module");
                List<string> refFulNames = Program.ToFullNameIfNot(Solution.Name, refs);
                for (int i = 0; i < refFulNames.Count; ++i)
                    refFulNames[i] = Program.FullModuleNameToFullClassName(refFulNames[i]);
                ModuleStartOrder = Program.CompileModuleRef(refFulNames, $"Project={Name} ModuleStartOrder");
            }

            foreach (Service service in Services.Values)
            {
                service.Compile();
            }
        }

        /// setup in make
        public List<Module> AllOrderDefineModules { get; private set; }

        public SortedDictionary<string, Protocol> AllProtocols { get; } = new();
        public SortedDictionary<string, Table> AllTables { get; } = new();
        public SortedDictionary<string, Types.Bean> AllBeans { get; } = new();
        public SortedDictionary<string, Types.BeanKey> AllBeanKeys { get; } = new();

        internal bool SkipBuiltin(string fullName) => BuiltinNotGen && fullName.StartsWith("Zeze.Builtin.", StringComparison.Ordinal);
        internal string JavaCommonDir => this is Component || string.IsNullOrEmpty(CommonDir) ? GenDir : CommonDir;

        internal Dictionary<Types.DynamicDefinition, SortedDictionary<long, Types.Bean>> Extensions { get; } = new();

        private void CollectExtensions(ModuleSpace space)
        {
            foreach (var extension in space.Extensions)
            {
                var target = extension.Target;
                target.CollectKinds();
                if (!Extensions.TryGetValue(target, out var values))
                {
                    values = new();
                    foreach (var pair in target.RealBeans)
                        values.Add(pair.Key, pair.Value);
                    Extensions.Add(target, values);
                }
                foreach (var bean in extension.Beans)
                {
                    if (target.HasBean && bean.OnlyData)
                        throw new Exception($"Cannot extend {target.FullName} with Data-only {bean.FullName}");
                    if (target.HasData)
                        bean.Depends(Program.DataBeans, null);
                    if (!values.TryAdd(bean.TypeId, bean))
                        throw new Exception($"Duplicate candidate or typeId for {target.FullName}: {bean.FullName}");
                }
            }
        }

        internal void Prepare(java.DynamicMapping mappings)
        {
            if (Platform.Length == 0)
                Platform = "java";

            MakingInstance = this;
            AllOrderDefineModules = IncludeAllModules.Equals("true") ? GetSolutionAllModules() : GetAllOrderdRefModules();

            CollectExtensions(Solution);
            foreach (var module in AllOrderDefineModules)
                CollectExtensions(module);

            var _AllProtocols = new HashSet<Protocol>();
            foreach (Module mod in AllOrderDefineModules) // 这里本不该用 AllModules。只要第一层的即可，里面会递归。
            {
                if (SkipBuiltin(mod.FullName))
                    continue;
                mod.Depends(_AllProtocols);
            }
            foreach (var p in _AllProtocols)
                AllProtocols[p.FullName] = p;

            var _AllTables = new HashSet<Table>();
            foreach (Module mod in AllOrderDefineModules) // 这里本不该用 AllModules。只要第一层的即可，里面会递归。
            {
                if (SkipBuiltin(mod.FullName))
                    continue;
                mod.Depends(_AllTables);
            }
            foreach (var t in _AllTables)
                AllTables[t.FullName] = t;

            var _AllBeans = new HashSet<Types.Bean>();
            var _AllBeanKeys = new HashSet<Types.BeanKey>();
            string parent = Program.Debug ? "Project(" + Name + ')' : null;
            {
                HashSet<Types.Type> depends = new HashSet<Types.Type>();
                foreach (var (target, values) in Extensions)
                    foreach (var (id, bean) in values)
                        if (!target.RealBeans.ContainsKey(id) && bean.Space.Solution == Solution)
                            bean.Depends(depends, parent);
                foreach (Protocol protocol in AllProtocols.Values)
                {
                    protocol.Depends(depends, parent);
                }
                if (false == Platform.Equals("simplecs"))
                {
                    foreach (Table table in AllTables.Values)
                    {
                        table.Depends(depends, parent);
                    }
                    // 加入模块中定义的所有bean和beankey。
                    foreach (Module mod in AllOrderDefineModules)
                    {
                        var parent1 = parent != null ? parent + ".Module(" + mod.FullName + ')' : null;
                        if (SkipBuiltin(mod.FullName))
                            continue;
                        foreach (var b in mod.BeanKeys.Values)
                            b.Depends(depends, parent1);
                        foreach (var b in mod.Beans.Values)
                        {
                            b.Depends(depends, parent1);
                            if (b.OnlyData)
                                depends.Add(b); // OnlyData的Bean都生成,不根据依赖了
                        }
                    }
                }

                // 加入额外引用的bean,beankey，一般引入定义在不是本项目模块中的。
                foreach (string n in Program.Refs(Self, "bean"))
                {
                    Program.GetNamedObject<Types.Bean>(n).Depends(depends, parent);
                }

                foreach (string n in Program.Refs(Self, "beankey"))
                {
                    Program.GetNamedObject<Types.BeanKey>(n).Depends(depends, parent);
                }

                foreach (Types.Type type in depends)
                {
                    if (type.IsBean || type.IsRocks)
                    {
                        if (type.IsKeyable)
                            _AllBeanKeys.Add(type as Types.BeanKey);
                        else if (type is Bean)
                            _AllBeans.Add(type as Types.Bean);
                    }
                }
            }
            foreach (var b in _AllBeans)
            {
                AllBeans[b.FullName] = b;
                b.DetectCircle(new HashSet<Types.Type>());
                if (false == string.IsNullOrEmpty(b.Version) && false == IsTableValueType(b))
                {
                    Console.WriteLine($"WARNING: bean '{b.FullName}' has version but never use in any table.");
                }
            }
            foreach (var b in _AllBeanKeys)
            {
                AllBeanKeys[b.FullName] = b;
                b.DetectCircle(new HashSet<Types.Type>());
            }

            DeleteBuiltinIf(AllBeanKeys);
            DeleteBuiltinIf(AllBeans);
            DeleteBuiltinIf(AllProtocols);
            DeleteBuiltinIf(AllTables);

            if (Platform == "java" || Platform == "zeze+java")
                WithSolutionName(() => mappings.Collect(this));
        }

        internal void Make()
        {
            MakingInstance = this;
            // 设置Module被哪个Service引用。必须在Make前设置。换 Project 会覆盖调引用。
            foreach (Service service in Services.Values)
            {
                service.SetModuleReference();
            }

            WithSolutionName(MakePlatform);
        }

        internal void WithSolutionName(Action generate)
        {
            if (string.IsNullOrEmpty(SolutionName))
            {
                generate();
                return;
            }
            var saved = new Dictionary<Solution, string>();
            foreach (var sol in Program.Solutions.Values)
            {
                if (sol.Name == "Zeze")
                    continue;
                saved.Add(sol, sol.Name);
                sol.Name = SolutionName + sol.Name;
            }
            try
            {
                generate();
            }
            finally
            {
                foreach (var e in saved)
                    e.Key.Name = e.Value;
            }
        }

        private void DeleteBuiltinIf<T>(SortedDictionary<string, T> all)
        {
            var collect = new List<string>();
            foreach (var key in all.Keys)
                if (SkipBuiltin(key))
                    collect.Add(key);
            foreach (var key in collect)
                all.Remove(key);
        }

        public bool IsTableValueType(Bean bean)
        {
            foreach (var t in AllTables.Values)
            {
                if (t.ValueType == bean)
                    return true;
            }
            return false;
        }

        protected virtual void MakePlatform()
        {
            switch (Platform)
            {
                //case "cs":
                //    new global::Zeze.Gen.cs.Maker(this).Make();
                //    break;
                case "luaclient":
                    new Zeze.Gen.luaClient.Maker(this).Make();
                    break;
                //case "cs+luaclient":
                //    new global::Zeze.Gen.cs.Maker(this).Make();
                //    new Zeze.Gen.luaClient.Maker(this).Make();
                //    break;
                case "cxx":
                    var cxx = new cxx.Maker(this);
                    cxx.MakeCxx();
                    break;
                case "ts":
                case "cxx+ts":
                    new ts.Maker(this).Make();
                    break;
                //case "cs+ts":
                //    new global::Zeze.Gen.cs.Maker(this).Make();
                //    new ts.Maker(this).Make();
                //    break;
                case "java":
                    new java.Maker(this).Make();
                    break;
                case "conf+cs":
                    new confcs.Maker(this).Make();
                    break;
                case "simplecs":
                    new confcs.Maker(this).MakeSimple();
                    break;
                case "conf+cs+net":
                    {
                        // 警告，confcs.Maker为了简化，没有生成Gen目录，而是直接放到ProjectName下，这样和需要实现的代码混在一起，
                        // 会导致自己实现代码被删除，所以不能直接使用confcs.Maker。
                        // 这个platform有网络协议以及模块。需要重新写一份MakeConfCsNet，
                        // 选择需要生成的内容以及重新定义生成目录。

                        new cs.Maker(this).MakeConfCsNet();
                    }
                    break;
                case "python":
                    new python.Maker(this).Make();
                    break;
                default:
                    throw new Exception("Project: unsupport platform: " + Platform);
            }
            Program.FlushOutputs();
        }
    }
}
