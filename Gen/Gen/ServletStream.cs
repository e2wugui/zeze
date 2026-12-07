using System;
using System.Xml;
using Zeze.Transaction;

namespace Zeze.Gen
{
    public class ServletStream
    {
        public ModuleSpace Space { get; private set; }
        public string Name { get; }
        public TransactionLevel TransactionLevel { get; } = TransactionLevel.None;

        public ServletStream(ModuleSpace space, XmlElement self)
        {
            Space = space;
            Name = self.GetAttribute("name").Trim();
            Program.CheckReserveName(Name, space.Path());

            var tLevel = self.GetAttribute("TransactionLevel");
            if (tLevel.Length > 0)
            {
                TransactionLevel = Enum.Parse<TransactionLevel>(tLevel);
                if (TransactionLevel != TransactionLevel.None)
                    throw new Exception($"servletstream '{space.Path()}.{Name}' requires TransactionLevel.None, got {TransactionLevel}");
            }

            space.Add(this);
        }
    }
}
