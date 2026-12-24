using System.IO;
using System.Linq;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class Construct : Visitor
    {
		readonly StreamWriter sw;
		readonly Variable variable;
		readonly string prefix;
        readonly string beanName;
        readonly string varName;

        public static void Make(Bean bean, StreamWriter sw, string prefix)
		{
			sw.WriteLine(prefix + "@SuppressWarnings(\"deprecation\")");
			sw.WriteLine(prefix + "public " + bean.Name + "() {");
            var hasImmutable = false;
            foreach (var var in bean.Variables)
            {
                if (var.VariableType.IsImmutable && false == bean.Version.Equals(var.Name))
                    hasImmutable = true;
                var.VariableType.Accept(new Construct(sw, var, prefix + "    ", bean.Name, var.NamePrivate));
            }
            sw.WriteLine(prefix + "}");
			sw.WriteLine();
            if (hasImmutable)
            {
                sw.WriteLine(prefix + "@SuppressWarnings(\"deprecation\")");
                sw.Write(prefix + "public " + bean.Name + '(');
                var first = true;
                foreach (var var in bean.Variables)
                {
                    if (var.VariableType.IsImmutable && false == bean.Version.Equals(var.Name))
                    {
                        if (first)
                            first = false;
                        else
                            sw.Write(", ");
                        var typeName = TypeName.GetName(var.VariableType);
                        if (!var.VariableType.IsJavaPrimitive)
                            typeName = JSpecify.NullableOnLastName(typeName);
                        sw.Write($"{typeName} {var.NamePrivate}_");
                    }
                }

                sw.WriteLine(") {");
                foreach (var var in bean.Variables)
                {
                    if (var.VariableType.IsImmutable)
                    {
                        if (false == bean.Version.Equals(var.Name))
                        {
                            if (!var.VariableType.IsJavaPrimitive)
                            {
                                sw.WriteLine($"{prefix}    if ({var.NamePrivate}_ == null)");
                                var.VariableType.Accept(new Construct(sw, var, prefix + "        ", bean.Name, var.NamePrivate + '_'));
                            }
                            sw.WriteLine($"{prefix}    {var.NamePrivate} = {var.NamePrivate}_;");
                        }
                    }
                    else
                        var.VariableType.Accept(new Construct(sw, var, prefix + "    ", bean.Name, var.NamePrivate));
                }

                sw.WriteLine(prefix + "}");
                sw.WriteLine();
            }
        }

        private static bool AllocatesDefault(Variable v) =>
            v.VariableType is Bean or BeanKey or TypeDynamic ||
            v.Initial.Length > 0 && v.VariableType is TypeVector2 or TypeVector2Int or TypeVector3
                or TypeVector3Int or TypeVector4 or TypeQuaternion or TypeDecimal;

        // 仅为会丢弃默认值的 Bean 生成。公开字段构造器只接受不可变类型，不会与本签名冲突。
        public static bool MakeCopy(Bean bean, StreamWriter sw, string prefix, bool withUnknown)
        {
            if (!bean.Variables.Any(AllocatesDefault))
                return false;

            sw.WriteLine(prefix + "@SuppressWarnings(\"deprecation\")");
            sw.WriteLine($"{prefix}private {bean.Name}({bean.Name} _o_) {{");
            var inner = prefix + "    ";
            foreach (var v in bean.Variables)
            {
                var name = v.NamePrivate;
                var type = v.VariableType;
                if (type is Bean)
                {
                    sw.WriteLine($"{inner}{name} = new Zeze.Transaction.Collections.CollOne<>(_o_.{name}.getValue().copy(), {TypeName.GetName(type)}::new);");
                    sw.WriteLine($"{inner}{name}.variableId({v.Id});");
                }
                else if (type is TypeDynamic)
                    sw.WriteLine($"{inner}{name} = _o_.{name}.copy();");
                else
                {
                    // 集合及只读视图仍按原方式初始化，赋值沿用事务可见的 getter 和原深拷贝规则。
                    if (!type.IsImmutable)
                        type.Accept(new Construct(sw, v, inner, bean.Name, name));
                    type.Accept(new Assign(v, sw, inner, Assign.Mode.BeanFromBean));
                }
            }
            if (withUnknown)
                sw.WriteLine(inner + "_unknown_ = _o_._unknown_;");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            return true;
        }

        public static void Make(BeanKey bean, StreamWriter sw, string prefix)
        {
            sw.WriteLine(prefix + "// for decode only");
            sw.WriteLine(prefix + "public " + bean.Name + "() {");
            foreach (Variable var in bean.Variables)
                var.VariableType.Accept(new Construct(sw, var, prefix + "    ", bean.Name, var.NamePrivate));
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        public Construct(StreamWriter sw, Variable variable, string prefix, string beanName, string varName)
		{
			this.sw = sw;
			this.variable = variable;
			this.prefix = prefix;
            this.beanName = beanName;
            this.varName = varName;
        }

		void Initial()
		{
            string value = variable.Initial;
			if (value.Length > 0)
				sw.WriteLine(prefix + varName + " = " + value + ";");
		}

        public void Visit(TypeBool type)
        {
            Initial();
        }

        public void Visit(TypeByte type)
        {
            Initial();
        }

        public void Visit(TypeShort type)
        {
            Initial();
        }

        public void Visit(TypeInt type)
        {
            Initial();
        }

        public void Visit(TypeLong type)
        {
            Initial();
        }

        public void Visit(TypeFloat type)
        {
            Initial();
        }

        public void Visit(TypeDouble type)
        {
            Initial();
        }

        public void Visit(TypeBinary type)
        {
            sw.WriteLine(prefix + varName + " = Zeze.Net.Binary.Empty;");
        }

        public void Visit(TypeString type)
        {
            sw.WriteLine(prefix + varName + " = \"" + variable.Initial + "\";");
        }

        public void Visit(TypeList type)
        {
            string typeName = TypeName.GetNameOmitted(type) + "<>";
            // 集合meta常量化：dynamic/非dynamic统一走静态meta（声明见BeanFormatter的
            // GenDynamicSpecialMethod/GenCollectionMetaDefine），消除每bean实例化的工厂缓存探测。
            sw.WriteLine(prefix + varName + $" = new {typeName}(meta1{varName});");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
        }

        public void Visit(TypeSet type)
        {
            string typeName = TypeName.GetNameOmitted(type) + "<>";
            sw.WriteLine(prefix + varName + $" = new {typeName}(meta1{varName});");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
        }

        public void Visit(TypeMap type)
        {
            string typeName = TypeName.GetNameOmitted(type) + "<>";
            sw.WriteLine(prefix + varName + $" = new {typeName}(meta2{varName});");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
            /*
            var key = TypeName.GetName(type.KeyType);
            var value = type.ValueType.IsNormalBean
                ? TypeName.GetName(type.ValueType) + "ReadOnly"
                : TypeName.GetName(type.ValueType);
            var readonlyTypeName = $"Zeze.Transaction.Collections.PMapReadOnly<{key},{value},{TypeName.GetName(type.ValueType)}>";
            sw.WriteLine($"{prefix}{varName}ReadOnly = new {readonlyTypeName}({varName});");
            */
        }

        public void Visit(TypeSortedMap type)
        {
            string typeName = TypeName.GetNameOmitted(type) + "<>";
            sw.WriteLine(prefix + varName + $" = new {typeName}(meta2{varName});");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
            /*
            var key = TypeName.GetName(type.KeyType);
            var value = type.ValueType.IsNormalBean
                ? TypeName.GetName(type.ValueType) + "ReadOnly"
                : TypeName.GetName(type.ValueType);
            var readonlyTypeName = $"Zeze.Transaction.Collections.PMapReadOnly<{key},{value},{TypeName.GetName(type.ValueType)}>";
            sw.WriteLine($"{prefix}{varName}ReadOnly = new {readonlyTypeName}({varName});");
            */
        }

        public void Visit(Bean type)
        {
            string typeName = TypeName.GetName(type);
            sw.WriteLine(prefix + varName + $" = new Zeze.Transaction.Collections.CollOne<>(new {typeName}({variable.Initial}), {typeName}::new);");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
        }

        public void Visit(BeanKey type)
        {
            sw.WriteLine(prefix + varName + $" = new {TypeName.GetName(type)}({variable.Initial});");
        }

        public void Visit(TypeDynamic type)
        {
            sw.WriteLine(prefix + varName + " = new DynamicBean_" + variable.Name + "();");
        }

        void InitialVector(Type type)
        {
            if (variable.Initial.Length > 0)
                sw.WriteLine(prefix + varName + " = new " + TypeName.GetName(type) + "(" + variable.Initial + ");");
            else
                sw.WriteLine(prefix + varName + " = " + TypeName.GetName(type) + ".ZERO;");
        }

        public void Visit(TypeVector2 type)
        {
            InitialVector(type);
        }

        public void Visit(TypeVector2Int type)
        {
            InitialVector(type);
        }

        public void Visit(TypeVector3 type)
        {
            InitialVector(type);
        }

        public void Visit(TypeVector3Int type)
        {
            InitialVector(type);
        }

        public void Visit(TypeVector4 type)
        {
            InitialVector(type);
        }

        public void Visit(TypeQuaternion type)
        {
            InitialVector(type);
        }

        public void Visit(TypeDecimal type)
        {
            string value = variable.Initial;
            if (value.Length > 0)
                sw.WriteLine(prefix + varName + " = new java.math.BigDecimal(\"" + value + "\", java.math.MathContext.DECIMAL128);");
            else
                sw.WriteLine(prefix + varName + " = java.math.BigDecimal.ZERO;");
        }

        public void Visit(TypeGTable type)
        {
            string rowKey = BoxingName.GetBoxingName(type.RowKeyType);
            string colKey = BoxingName.GetBoxingName(type.ColKeyType);
            string value = BoxingName.GetBoxingName(type.ValueType);

            string typeName = TypeName.GetNameOmitted(type);
            // dynamic值同样经factory{varName}（GenDynamicSpecialMethod发的四参getFactory，
            // FND8-33 A1）——旧meta2{varName}引用的字段从未发射且GTable2无该构造器。
            sw.WriteLine(prefix + varName + $" = new {typeName}<>(factory{varName});");
            sw.WriteLine(prefix + varName + $".variableId({variable.Id});");
        }
    }
}
