using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class PropertyReadOnly : Visitor
    {
        readonly StreamWriter sw;
        readonly Variable var;
        readonly string prefix;

        public static void Make(Bean bean, StreamWriter sw, string prefix)
        {
            sw.WriteLine($"{prefix}long typeId();");
            sw.WriteLine($"{prefix}int preAllocSize();");
            sw.WriteLine($"{prefix}void encode(Zeze.Serialize.ByteBuffer _o_);");
            sw.WriteLine($"{prefix}void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);");
            sw.WriteLine($"{prefix}boolean negativeCheck();");
            sw.WriteLine($"{prefix}{bean.Name} copy();");
            if (Program.isData(bean))
                sw.WriteLine($"{prefix}{bean.Name}.Data toData();");
            sw.WriteLine($"{prefix}void buildString(StringBuilder _s_, int _l_);");
            sw.WriteLine($"{prefix}long objectId();");
            sw.WriteLine($"{prefix}int variableId();");
            // 与基类 Zeze.Transaction.Bean.tableKey() 的可空契约保持一致（rootInfo 未定时返回 null）。
            sw.WriteLine($"{prefix}@Nullable TableKey tableKey();");
            sw.WriteLine($"{prefix}boolean isManaged();");
            sw.WriteLine($"{prefix}java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();");
            if (bean.Variables.Count > 0)
                sw.WriteLine();
            foreach (Variable var in bean.Variables)
            {
                if (bean.Version.Equals(var.Name))
                    sw.WriteLine($"{prefix}long version();");
                else
                    var.VariableType.Accept(new PropertyReadOnly(sw, var, prefix));
            }
        }

        public PropertyReadOnly(StreamWriter sw, Variable var, string prefix)
        {
            this.sw = sw;
            this.var = var;
            this.prefix = prefix;
        }

        void WriteProperty(Type type)
        {
            sw.WriteLine(prefix + TypeName.GetName(type) + " " + var.Getter + ";");
        }

        public void Visit(TypeBool type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeByte type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeShort type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeInt type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeLong type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeFloat type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeDouble type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeBinary type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeString type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeList type) => WriteCollection(type);
        public void Visit(TypeSet type) => WriteCollection(type);
        public void Visit(TypeMap type) => WriteCollection(type);
        public void Visit(TypeSortedMap type) => WriteCollection(type);
        public void Visit(TypeGTable type) => WriteCollection(type);

        private void WriteCollection(Type type)
        {
            sw.WriteLine($"{prefix}{TypeName.GetReadOnlyCollection(type).Name} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(Bean type)
        {
            sw.WriteLine($"{prefix}{TypeName.GetReadOnlyName(type)} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(BeanKey type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeDynamic type)
        {
            sw.WriteLine($"{prefix}{TypeName.GetReadOnlyName(type)} get{var.NameUpper1}ReadOnly();");
            foreach (Bean real in type.RealBeans.Values)
            {
                string rname = TypeName.GetName(real);
                sw.WriteLine($"{prefix}{rname}ReadOnly get{var.NameUpper1}_{real.Space.Path("_", real.Name)}ReadOnly();");
            }
        }

        public void Visit(TypeQuaternion type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeVector2 type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeVector2Int type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeVector3 type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeVector3Int type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeVector4 type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeDecimal type)
        {
            WriteProperty(type);
        }
    }
}
