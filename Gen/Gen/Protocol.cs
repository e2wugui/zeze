using System;
using System.Collections.Generic;
using System.Xml;
using Zeze.Transaction;

namespace Zeze.Gen
{
    public class Protocol
    {
        public ModuleSpace Space { get; }
        public string Name { get; }

        public string ShortNameIf(ModuleSpace holder)
        {
            return holder == Space ? Name : FullName;
        }

        public int Id { get; }
        public long TypeId => (long)Space.Id << 32 | (Id & 0xffff_ffff);
        public string Argument { get; }
        public string Base { get; }
        public string Handle { get; }
        public int HandleFlags { get; }
        public TransactionLevel TransactionLevel { get; } = TransactionLevel.Serializable;
        public List<Types.Enum> Enums { get; } = new();
        public string FullName => Space.Path(".", Name);
        public string Comment { get; private set; }
        public bool UseData { get; private set; }

        // setup in compile
        public Types.Type ArgumentType { get; private set; }

        public const int eCriticalPlus = 0;
        public const int eCritical = 1;
        public const int eNormal = 2;
        public const int eSheddable = 3;

        public int CriticalLevel { get; } = eCriticalPlus;

        public Protocol(ModuleSpace space, XmlElement self) : this(space, self, space.ProtocolBase)
        {
        }

        protected Protocol(ModuleSpace space, XmlElement self, string defaultBase)
        {
            Space = space;
            Name = self.GetAttribute("name").Trim();
            Program.CheckReserveName(Name, space.Path());
            space.Add(this);

            string attr = self.GetAttribute("id");
            Id = attr.Length > 0 ? int.Parse(attr) : Util.FixedHash.Hash32(FullName);
            if (Id == 0)
                throw new Exception("Protocol.id can not be zero.");
            space.ProtocolIdRanges.CheckAdd(Id);

            Argument = self.GetAttribute("argument");
            Base = self.GetAttributeNode("base")?.Value ?? defaultBase;
            Handle = self.GetAttribute("handle");
            HandleFlags = Program.ToHandleFlags(Handle, FullName);

            var tlevel = self.GetAttribute("NoProcedure"); // 兼容旧的配置
            if (tlevel.Length > 0)
            {
                if ("true".Equals(tlevel))
                    TransactionLevel = TransactionLevel.None;
                else if ("false".Equals(tlevel))
                    TransactionLevel = TransactionLevel.Serializable;
                else
                    TransactionLevel = (TransactionLevel)Enum.Parse(typeof(TransactionLevel), tlevel);
            }
            else
            {
                tlevel = self.GetAttribute("TransactionLevel");
                if (tlevel.Length > 0)
                    TransactionLevel = (TransactionLevel)Enum.Parse(typeof(TransactionLevel), tlevel);
                else if (false == string.IsNullOrEmpty(space.DefaultTransactionLevel))
                    TransactionLevel = (TransactionLevel)Enum.Parse(typeof(TransactionLevel), space.DefaultTransactionLevel);
            }

            UseData = self.GetAttribute("UseData") switch
            {
                "true" => true,
                "false" => false,
                _ => space.UseData
            };

            attr = self.GetAttribute("CriticalLevel");
            if (!string.IsNullOrEmpty(attr))
            {
                if (int.TryParse(attr, out var critical))
                {
                    CriticalLevel = critical;
                    if (CriticalLevel < eCriticalPlus || CriticalLevel > eSheddable)
                        throw new Exception("invalid critical level " + attr + " " + FullName);
                }
                else
                {
                    switch (attr)
                    {
                        case "Sheddable": CriticalLevel = eSheddable; break;
                        case "Normal": CriticalLevel = eNormal; break;
                        case "Critical": CriticalLevel = eCritical; break;
                        case "CriticalPlus": CriticalLevel = eCriticalPlus; break;
                        default:
                            throw new Exception("invalid critical level " + attr + " " + FullName);
                    }
                }
            }

            Comment = Types.Bean.GetComment(self);

            XmlNodeList childNodes = self.ChildNodes;
            foreach (XmlNode node in childNodes)
            {
                if (XmlNodeType.Element != node.NodeType)
                    continue;

                XmlElement e = (XmlElement)node;

                string nodename = e.Name;
                switch (e.Name)
                {
                    case "enum":
                        Add(new Types.Enum(e));
                        break;
                    default:
                        throw new Exception("node=" + nodename);
                }
            }
        }

        public void Add(Types.Enum e)
        {
            Enums.Add(e); // check duplicate
        }

        public virtual void Compile()
        {
            ArgumentType = Argument.Length > 0 ? Types.Type.Compile(Space, Argument) : null;
        }

        public virtual void Depends(HashSet<Types.Type> depends, string parent)
        {
            if (parent != null)
                parent += ".Protocol(" + FullName + ')';
            ArgumentType?.Depends(depends, parent);
        }
    }
}
