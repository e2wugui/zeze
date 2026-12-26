using System.IO;
using System.Collections.Generic;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class Property : Visitor
    {
        readonly StreamWriter sw;
        readonly Variable var;
        readonly string prefix;

        public static void Make(Bean bean, StreamWriter sw, string prefix)
        {
            if (bean.MapKeyTypes.Count > 0)
            {
                sw.WriteLine($"{prefix}private transient @Nullable Object __zeze_map_key__;");
                sw.WriteLine();
                sw.WriteLine($"{prefix}@Override");
                sw.WriteLine($"{prefix}public @Nullable Object mapKey() {{");
                sw.WriteLine($"{prefix}    return __zeze_map_key__;");
                sw.WriteLine($"{prefix}}}");
                sw.WriteLine();
                sw.WriteLine($"{prefix}@Override");
                sw.WriteLine($"{prefix}public void mapKey(Object _v_) {{");
                sw.WriteLine($"{prefix}    __zeze_map_key__ = _v_;");
                sw.WriteLine($"{prefix}}}");
                sw.WriteLine();
            }

            bool hasVH = false;
            foreach (Variable var in bean.Variables)
            {
                if (var.VariableType.IsImmutable && !bean.Version.Equals(var.Name))
                {
                    sw.WriteLine($"{prefix}private static final java.lang.invoke.VarHandle vh_{var.Name};");
                    hasVH = true;
                }
            }
            if (hasVH)
            {
                sw.WriteLine();
                sw.WriteLine($"{prefix}static {{");
                sw.WriteLine($"{prefix}    var _l_ = java.lang.invoke.MethodHandles.lookup();");
                sw.WriteLine($"{prefix}    try {{");
                foreach (Variable var in bean.Variables)
                {
                    if (var.VariableType.IsImmutable && !bean.Version.Equals(var.Name))
                        sw.WriteLine($"{prefix}        vh_{var.Name} = _l_.findVarHandle({bean.Name}.class, \"{var.NamePrivate}\", {TypeName.GetName(var.VariableType)}.class);");
                }
                sw.WriteLine($"{prefix}    }} catch (ReflectiveOperationException _e_) {{");
                sw.WriteLine($"{prefix}        throw Zeze.Util.Task.forceThrow(_e_);");
                sw.WriteLine($"{prefix}    }}");
                sw.WriteLine($"{prefix}}}");
                sw.WriteLine();
            }

            foreach (Variable var in bean.Variables)
            {
                if (bean.Version.Equals(var.Name))
                {
                    // 版本变量生成特殊 private getter、setter，仅给Encode，Decode用。
                    sw.WriteLine($"{prefix}long get{var.NameUpper1}() {{");
                    sw.WriteLine($"{prefix}    return {var.NamePrivate};");
                    sw.WriteLine($"{prefix}}}");
                    sw.WriteLine();
                    sw.WriteLine($"{prefix}private void set{var.NameUpper1}(long _v_) {{");
                    sw.WriteLine($"{prefix}    {var.NamePrivate} = _v_;");
                    sw.WriteLine($"{prefix}}}");
                    sw.WriteLine();
                    // 重载实现 Bean.Version 接口
                    sw.WriteLine($"{prefix}@Override");
                    sw.WriteLine($"{prefix}public long version() {{");
                    sw.WriteLine($"{prefix}    return {var.NamePrivate};");
                    sw.WriteLine($"{prefix}}}");
                    sw.WriteLine();
                    sw.WriteLine($"{prefix}@Override");
                    sw.WriteLine($"{prefix}public String versionVarName() {{");
                    sw.WriteLine($"{prefix}    return \"{var.Name}\";");
                    sw.WriteLine($"{prefix}}}");
                    sw.WriteLine();
                    sw.WriteLine($"{prefix}@Override");
                    sw.WriteLine($"{prefix}protected void version(long _v_) {{");
                    sw.WriteLine($"{prefix}    {var.NamePrivate} = _v_;");
                    sw.WriteLine($"{prefix}}}");
                    sw.WriteLine();
                    continue;
                }

                var.VariableType.Accept(new Property(sw, var, prefix));
            }
        }

        public Property(StreamWriter sw, Variable var, string prefix)
        {
            this.sw = sw;
            this.var = var;
            this.prefix = prefix;
        }

        public static string GetLogName(Type type)
        {
            return LogName.GetName(type);
        }

        void WriteProperty(Type type, bool checkNull = false)
        {
            var typeName = TypeName.GetName(type);
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine(prefix + "public " + typeName + " " + var.Getter + " {");
            sw.WriteLine(prefix + "    if (!isManaged())");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);");
            sw.WriteLine(prefix + "    if (_t_ == null)");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    var log = (" + LogName.GetName(type) + ")_t_.getLog(objectId() + " + var.Id + ");");
            sw.WriteLine(prefix + "    return log != null ? log.value : " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine(prefix + "public void " + var.Setter($"{typeName} _v_") + " {");
            if (checkNull)
            {
                sw.WriteLine(prefix + "    if (_v_ == null)");
                sw.WriteLine(prefix + "        throw new IllegalArgumentException();");
            }
            sw.WriteLine(prefix + "    if (!isManaged()) {");
            sw.WriteLine(prefix + "        " + var.NamePrivate + " = _v_;");
            sw.WriteLine(prefix + "        return;");
            sw.WriteLine(prefix + "    }");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);");
            sw.WriteLine(prefix + "    _t_.putLog(new " + LogName.GetName(type) + $"(this, {var.Id}, vh_{var.Name}, _v_));"); //
            sw.WriteLine(prefix + "}");
            sw.WriteLine();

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
            WriteProperty(type, true);
        }

        public void Visit(TypeString type)
        {
            var typeName = TypeName.GetName(type);
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine(prefix + "public " + typeName + " " + var.Getter + " {");
            sw.WriteLine(prefix + "    if (!isManaged())");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);");
            sw.WriteLine(prefix + "    if (_t_ == null)");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    var log = (" + LogName.GetName(type) + ")_t_.getLog(objectId() + " + var.Id + ");");
            sw.WriteLine(prefix + "    return log != null ? log.stringValue() : " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine(prefix + "public void " + var.Setter($"{typeName} _v_") + " {");
            sw.WriteLine(prefix + "    if (_v_ == null)");
            sw.WriteLine(prefix + "        throw new IllegalArgumentException();");
            sw.WriteLine(prefix + "    if (!isManaged()) {");
            sw.WriteLine(prefix + "        " + var.NamePrivate + " = _v_;");
            sw.WriteLine(prefix + "        return;");
            sw.WriteLine(prefix + "    }");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);");
            sw.WriteLine(prefix + "    _t_.putLog(new " + LogName.GetName(type) + $"(this, {var.Id}, vh_{var.Name}, _v_));"); //
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            if (type.getJsonType() != JsonType.None)
            {
                var parseName = type.getJsonType() == JsonType.JSON_OBJECT ? "Object" : "Array";
                sw.WriteLine(prefix + "/** 可写 JSON 仅在当前保存点内使用。进入或退出嵌套事务后请重新获取，勿跨保存点传递子对象。 */");
                sw.WriteLine(prefix + $"public {type.getJsonTypeClass()} get{var.NameUpper1}_{type.getJsonType().ToString()}() {{");
                sw.WriteLine(prefix + $"    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);");
                sw.WriteLine(prefix + "    var log = (" + LogName.GetName(type) + ")_t_.getLog(objectId() + " + var.Id + ");");
                sw.WriteLine(prefix + $"    {type.getJsonTypeClass()} _j_;");
                sw.WriteLine(prefix + "    if (log == null || log.getValue() instanceof String) {");
                sw.WriteLine(prefix + $"        var _v_ = null == log ? {var.NamePrivate} : log.stringValue();");
                sw.WriteLine(prefix + $"        _j_ = _v_.isEmpty() ? new {type.getJsonTypeClass()}() : com.alibaba.fastjson2.JSON.parse{parseName}(_v_);");
                sw.WriteLine(prefix + "        if (_j_ == null)");
                sw.WriteLine(prefix + "            throw new IllegalArgumentException(\"Writable JSON cannot be null\");");
                sw.WriteLine(prefix + "    } else {");
                sw.WriteLine(prefix + $"        _j_ = ({type.getJsonTypeClass()})log.getValue();");
                sw.WriteLine(prefix + "        if (!_t_.isLogSharedWithParent(log))");
                sw.WriteLine(prefix + "            return _j_;");
                sw.WriteLine(prefix + "        _j_ = com.alibaba.fastjson2.JSON.copy(_j_, com.alibaba.fastjson2.JSONWriter.Feature.WriteNulls);");
                sw.WriteLine(prefix + "    }");
                sw.WriteLine(prefix + $"    _t_.putLog(new {LogName.GetName(type)}(this, {var.Id}, vh_{var.Name}, _j_));");
                sw.WriteLine(prefix + "    return _j_;");
                sw.WriteLine(prefix + $"}}");
                sw.WriteLine();
            }
        }

        public void Visit(TypeList type) => WriteCollection(type);
        public void Visit(TypeSet type) => WriteCollection(type);
        public void Visit(TypeMap type) => WriteCollection(type);
        public void Visit(TypeSortedMap type) => WriteCollection(type);
        public void Visit(TypeGTable type) => WriteCollection(type);

        private void WriteCollection(Type type)
        {
            sw.WriteLine($"{prefix}public {TypeName.GetName(type)} {var.Getter} {{");
            sw.WriteLine($"{prefix}    return {var.NamePrivate};");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();

            var (name, raw) = TypeName.GetReadOnlyCollection(type);
            var source = type is TypeGTable ? var.NamePrivate + ".getPMap2()" : var.NamePrivate;
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public {name} {var.ReadOnlyGetter} {{");
            sw.WriteLine($"{prefix}    return new {raw}<>({source});");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
        }

        public void Visit(Bean type)
        {
            var typeName = TypeName.GetName(type);
            sw.WriteLine(prefix + "public " + typeName + " " + var.Getter + " {");
            sw.WriteLine(prefix + "    return " + var.NamePrivate + ".getValue();");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine(prefix + "public void " + var.Setter($"{typeName} _v_") + " {");
            sw.WriteLine(prefix + "    " + var.NamePrivate + ".setValue(_v_);");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public {TypeName.GetReadOnlyName(type)} get{var.NameUpper1}ReadOnly() {{");
            sw.WriteLine($"{prefix}    return {var.NamePrivate}.getValue();");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
        }

        public void Visit(BeanKey type)
        {
            var typeName = TypeName.GetName(type);
            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine(prefix + "public " + typeName + " " + var.Getter + " {");
            sw.WriteLine(prefix + "    if (!isManaged())");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);");
            sw.WriteLine(prefix + "    if (_t_ == null)");
            sw.WriteLine(prefix + "        return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "    @SuppressWarnings(\"unchecked\")");
            sw.WriteLine(prefix + "    var log = (" + LogName.GetName(type) + ")_t_.getLog(objectId() + " + var.Id + ");");
            sw.WriteLine(prefix + "    return log != null ? log.value : " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine(prefix + "public void " + var.Setter($"{typeName} _v_") + " {");
            sw.WriteLine(prefix + "    if (_v_ == null)");
            sw.WriteLine(prefix + "        throw new IllegalArgumentException();");
            sw.WriteLine(prefix + "    if (!isManaged()) {");
            sw.WriteLine(prefix + "        " + var.NamePrivate + " = _v_;");
            sw.WriteLine(prefix + "        return;");
            sw.WriteLine(prefix + "    }");
            sw.WriteLine(prefix + "    var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);");
            sw.WriteLine(prefix + $"    _t_.putLog(new Zeze.Transaction.Logs.LogBeanKey<>(this, {var.Id}, vh_{var.Name}, _v_));");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        public void Visit(TypeDynamic type)
        {
            var typeName = TypeName.GetName(type);
            sw.WriteLine($"{prefix}public {typeName} {var.Getter} {{");
            sw.WriteLine($"{prefix}    return {var.NamePrivate};");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
            foreach (Bean real in type.RealBeans.Values)
            {
                string rname = TypeName.GetName(real);
                string pname = "get" + var.NameUpper1 + "_" + real.Space.Path("_", real.Name) + "()";
                sw.WriteLine(prefix + "public " + rname + " " + pname + " {");
                sw.WriteLine(prefix + "    return (" + rname + ")" + var.NamePrivate + ".getBean();");
                sw.WriteLine(prefix + "}");
                sw.WriteLine();
                sw.WriteLine(prefix + $"public void {var.Setter($"{rname} _v_")} {{");
                sw.WriteLine(prefix + "    " + var.NamePrivate + ".setBean(_v_);");
                sw.WriteLine(prefix + "}");
                sw.WriteLine();
                //sw.WriteLine(prefix + rname + "ReadOnly " + beanNameReadOnly + "." + pname + " => " + pname + ";");
                //sw.WriteLine();
            }

            sw.WriteLine($"{prefix}@Override");
            sw.WriteLine($"{prefix}public {TypeName.GetReadOnlyName(type)} get{var.NameUpper1}ReadOnly() {{");
            sw.WriteLine($"{prefix}    return {var.NamePrivate};");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
            foreach (Bean real in type.RealBeans.Values)
            {
                string rname = TypeName.GetName(real);
                sw.WriteLine($"{prefix}@Override");
                sw.WriteLine($"{prefix}public {rname}ReadOnly get{var.NameUpper1}_{real.Space.Path("_", real.Name)}ReadOnly() {{");
                sw.WriteLine($"{prefix}    return ({rname}){var.NamePrivate}.getBean();");
                sw.WriteLine($"{prefix}}}");
                sw.WriteLine();
            }
        }

        private void WriteSimpleProperty(Type type)
        {
            sw.WriteLine(prefix + "public " + TypeName.GetName(type) + " " + var.Getter + " {");
            sw.WriteLine(prefix + "    return " + var.NamePrivate + ";");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
            sw.WriteLine(prefix + "public void " + var.Setter($"{TypeName.GetName(type)} _v_") + " {");
            sw.WriteLine(prefix + "    " + var.NamePrivate + " = _v_;");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        public void Visit(TypeQuaternion type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeVector2 type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeVector2Int type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeVector3 type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeVector3Int type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeVector4 type)
        {
            WriteProperty(type, true);
        }

        public void Visit(TypeDecimal type)
        {
            WriteProperty(type, true);
        }
    }
}
