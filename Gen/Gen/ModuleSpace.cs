using System;
using System.Collections.Generic;
using System.IO;
using System.Xml;

namespace Zeze.Gen
{
    public class ModuleSpace
    {
        public string Name { get; internal set; }
        public string NamePinyin => Program.ToPinyin(Name);
        public ModuleSpace Parent { get; }
        public Util.Ranges ProtocolIdRanges { get; } = new Util.Ranges();
        public string DefaultTransactionLevel { get; private set; }
        public string ProtocolBase { get; }
        public string RpcBase { get; }
        public bool GenEquals { get; }
        public int Id { get; }
        public bool UseData { get; }
        public bool OnlyData { get; }

        public XmlElement Self { get; }

        public ModuleSpace GetRootModuleSpace()
        {
            ModuleSpace last = this;
            for (ModuleSpace p = Parent; p != null; p = p.Parent)
                last = p;
            return last;
        }

        public Solution Solution => (Solution)GetRootModuleSpace();

        public int PathDepth()
        {
            int depth = 0;
            var root = this;
            while (root.Parent != null)
            {
                root = root.Parent;
                ++depth;
            }
            return depth + root.Name.AsSpan().Count('.');
        }

        public List<string> Paths()
        {
            var path = new List<string>();
            var root = this;
            while (root.Parent != null)
            {
                path.Add(root.Name);
                root = root.Parent;
            }
            path.Reverse();
            path.InsertRange(0, root.Name.Split('.'));
            return path;
        }

        public string Path(string sep = ".", string ObjectName = null)
        {
            // Only the solution can contain dots. Keep file extensions in ObjectName intact.
            string path = Name;
            for (ModuleSpace p = Parent; p != null; p = p.Parent)
                path = p.Name + "." + path;
            if (sep != ".")
                path = path.Replace(".", sep);
            return ObjectName == null ? path : path + sep + ObjectName;
        }

        public string PathPinyin(string sep = ".", string ObjectName = null)
        {
            var path = string.Join(sep, Paths().ConvertAll(Program.ToPinyin));
            return ObjectName == null ? path : path + sep + ObjectName;
        }

        public string GetFullPath(string baseDir, string fileName =  null)
        {
            string fullName = Path(Convert.ToString(System.IO.Path.DirectorySeparatorChar));
            string fullDir = System.IO.Path.Combine(baseDir, fullName);
            if (fileName != null)
                fullDir = System.IO.Path.Combine(fullDir, fileName);
            return fullDir;
        }

        public StreamWriter OpenWriter(string baseDir, string fileName, bool overwrite = true)
        {
            return Program.OpenWriterNoPath(GetFullPath(baseDir), fileName, overwrite);
        }

        public Dictionary<string, Module> Modules { get; } = new();
        public SortedDictionary<string, Types.Bean> Beans { get; } = new();
        public SortedDictionary<string, Types.BeanKey> BeanKeys { get; } = new();
        public SortedDictionary<string, Protocol> Protocols { get; } = new();
        public SortedDictionary<string, Table> Tables { get; } = new();
        public SortedDictionary<string, Servlet> Servlets { get; } = new();
        public SortedDictionary<string, ServletStream> ServletStreams { get; } = new();
        public List<Types.Enum> Enums { get; } = new();
        public HashSet<Types.Bean> MappingClassBeans { get; } = new();
        // 从其他项目引入的协议，这个协议仅仅生成相关代码，但不会注册到Service也不会在Module中生成Handle。
        public SortedDictionary<string, Protocol> ProtocolsImport { get; } = new();
        public List<Protocol> ProtocolList { get; } = new();

        public void AddMappingClassBean(Types.Bean bean)
        {
            MappingClassBeans.Add(bean);
        }

        public void Add(ServletStream ss)
        {
            ServletStreams.Add(ss.Name, ss);
        }

        public void Add(Servlet servlet)
        {
            Servlets.Add(servlet.Name, servlet);
        }

        public void Add(Types.Enum e)
        {
            Enums.Add(e); // check duplicate
        }

        public void Add(Types.Bean bean)
        {
            Program.AddNamedObject(Path(".", bean.Name), bean);
            Beans.Add(bean.Name, bean);
        }
        public void Add(Types.BeanKey bean)
        {
            Program.AddNamedObject(Path(".", bean.Name), bean);
            BeanKeys.Add(bean.Name, bean);
        }

        public void Add(Protocol protocol)
        {
            Program.AddNamedObject(Path(".", protocol.Name), protocol);
            Protocols.Add(protocol.Name, protocol);
            ProtocolList.Add(protocol);
        }

        public void Add(Table table)
        {
            Program.AddNamedObject(Path(".", table.Name), table);
            Tables.Add(table.Name, table);
        }

        public ModuleSpace(ModuleSpace parent, XmlElement self, bool hasId = false)
        {
            Self = self;

            Parent = parent;
            Name = self.GetAttribute("name").Trim();
            if (parent == null)
            {
                foreach (var part in Name.Split('.'))
                {
                    Program.CheckReserveName(part, Name);
                    if (char.IsDigit(part[0]))
                        throw new Exception($"Invalid solution name '{Name}': '{part}' starts with a digit");
                }
            }
            else
                Program.CheckReserveName(Name, parent.Path());
            DefaultTransactionLevel = self.GetAttribute("DefaultTransactionLevel").Trim();
            ProtocolBase = self.GetAttributeNode("ProtocolBase")?.Value ?? parent?.ProtocolBase ?? "";
            RpcBase = self.GetAttributeNode("RpcBase")?.Value ?? parent?.RpcBase ?? "";
            GenEquals = parent != null && parent.GenEquals || self.GetAttribute("equals") == "true";
            switch (self.GetAttribute("UseData"))
            {
                case "true":
                    UseData = true;
                    OnlyData = false;
                    break;
                case "false":
                    UseData = false;
                    OnlyData = false;
                    break;
                case "only":
                    UseData = true;
                    OnlyData = true;
                    break;
                default:
                    UseData = parent is { UseData: true };
                    OnlyData = parent is { OnlyData: true };
                    break;
            }

            if (hasId)
            {
                Id = int.Parse(self.GetAttribute("id"));
                if (Id <= 0)
                    throw new Exception("module id <= 0 is reserved. @" + this.Path());

                Solution.ModuleIdAllowRanges.AssertInclude(Id);
                Solution.ModuleIdCurrentRanges.CheckAdd(Id);
            }
        }

        internal List<Types.DynamicExtension> Extensions { get; } = new();
        internal List<Types.DynamicDefinition> Dynamics { get; } = new();

        public virtual void Compile()
        {
            foreach (var extension in Extensions)
                extension.Resolve();
            foreach (var dynamicType in Dynamics)
                dynamicType.Resolve();
            foreach (Types.Bean bean in Beans.Values)
            {
                bean.Compile();
            }
            foreach (Types.BeanKey beanKey in BeanKeys.Values)
            {
                beanKey.Compile();
            }
            foreach (Protocol protocol in Protocols.Values)
            {
                protocol.Compile();
            }
            foreach (Table table in Tables.Values)
            {
                table.Compile();
            }
            foreach (Module module in Modules.Values)
            {
                module.Compile();
            }
            foreach (var p in Program.CompileProtocolRef(Program.Refs(Self, "protocolref")))
            {
                ProtocolIdRanges.CheckAdd(p.Id);
                Protocols.Add(p.Name, p);
                ProtocolList.Add(p);
            }
            foreach (var p in Program.CompileProtocolRef(Program.Refs(Self, "protocolref", "import")))
            {
                ProtocolIdRanges.CheckAdd(p.Id);
                ProtocolsImport.Add(p.Name, p);
            }
        }
    }
}
