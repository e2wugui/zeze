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

        public void Visit(TypeList type)
        {
            var v = BoxingName.GetBoxingName(type.ValueType);
            var t = type.ValueType.IsNormalBean ? $"PList2ReadOnly<{v}, {TypeName.GetReadOnlyName(type.ValueType)}>" : $"PList1ReadOnly<{v}>";
            sw.WriteLine($"{prefix}Zeze.Transaction.Collections.{t} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(TypeSet type)
        {
            var v = BoxingName.GetBoxingName(type.ValueType);
            var t = $"Zeze.Transaction.Collections.PSet1ReadOnly<{v}>";
            sw.WriteLine($"{prefix}{t} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(TypeMap type)
        {
            var k = BoxingName.GetBoxingName(type.KeyType);
            var v = BoxingName.GetBoxingName(type.ValueType);
            var t = type.ValueType.IsNormalBean ? $"PMap2ReadOnly<{k}, {v}, {TypeName.GetReadOnlyName(type.ValueType)}>" : $"PMap1ReadOnly<{k}, {v}>";
            sw.WriteLine($"{prefix}Zeze.Transaction.Collections.{t} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(TypeSortedMap type)
        {
            var k = BoxingName.GetBoxingName(type.KeyType);
            var v = BoxingName.GetBoxingName(type.ValueType);
            var t = type.ValueType.IsNormalBean ? $"PSortedMap2ReadOnly<{k}, {v}, {TypeName.GetReadOnlyName(type.ValueType)}>" : $"PSortedMap1ReadOnly<{k}, {v}>";
            sw.WriteLine($"{prefix}Zeze.Transaction.Collections.{t} get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(Bean type)
        {
            sw.WriteLine($"{prefix}{TypeName.GetName(type)}ReadOnly get{var.NameUpper1}ReadOnly();");
        }

        public void Visit(BeanKey type)
        {
            WriteProperty(type);
        }

        public void Visit(TypeDynamic type)
        {
            sw.WriteLine($"{prefix}Zeze.Transaction.DynamicBeanReadOnly get{var.NameUpper1}ReadOnly();");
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

        public void Visit(TypeGTable type)
        {
            string rowKey = BoxingName.GetBoxingName(type.RowKeyType);
            string colKey = BoxingName.GetBoxingName(type.ColKeyType);
            string value = BoxingName.GetBoxingName(type.ValueType);

            var valueReadOnly = type.ValueType.IsNormalBean ? TypeName.GetReadOnlyName(type.ValueType) : "";
            var beanMap = type.ValueType.IsNormalBean
                ? $"Zeze.Transaction.GTable.BeanMap2<{colKey}, {value}, {valueReadOnly}>"
                : $"Zeze.Transaction.GTable.BeanMap1<{colKey}, {value}>";
            var beanMapReadOnly = type.ValueType.IsNormalBean
                ? $"Zeze.Transaction.GTable.BeanMap2ReadOnly<{colKey}, {value}, {valueReadOnly}>"
                : $"Zeze.Transaction.GTable.BeanMap1ReadOnly<{colKey}, {value}>";
            var t = $"Zeze.Transaction.Collections.PMap2ReadOnly<{rowKey}, {beanMap}, {beanMapReadOnly}>";
            sw.WriteLine($"{prefix}{t} get{var.NameUpper1}ReadOnly();");
        }
    }
}
