using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class Assign : Visitor
    {
        public enum Mode
        {
            BeanFromBean,
            BeanFromData,
            DataFromBean,
            DataFromData,
            RocksFromRocks,
        }

        readonly StreamWriter sw;
        readonly Variable var;
        readonly string prefix;
        readonly Mode mode;
        readonly string param;
        readonly string transGetter;

        bool IsDataTarget => mode is Mode.DataFromBean or Mode.DataFromData;

        static void WriteAssignMethod(
            Bean bean,
            StreamWriter sw,
            string prefix,
            string paramType,
            string paramName,
            Mode mode,
            bool selfGuard,
            bool emptyMethodSuppress,
            string tailLine = null)
        {
            if (bean.Variables.Count > 0)
            {
                sw.WriteLine(prefix + $"public void assign({paramType} {paramName}) {{");
                if (selfGuard)
                {
                    sw.WriteLine(prefix + $"    if ({paramName} == this)");
                    sw.WriteLine(prefix + "        return;");
                }
            }
            else
            {
                if (emptyMethodSuppress)
                    sw.WriteLine(prefix + "@SuppressWarnings(\"EmptyMethod\")");
                sw.WriteLine(prefix + $"public void assign(@SuppressWarnings(\"unused\") {paramType} {paramName}) {{");
            }
            foreach (Variable var in bean.Variables)
                var.VariableType.Accept(new Assign(var, sw, prefix + "    ", mode));
            if (tailLine != null)
                sw.WriteLine(prefix + "    " + tailLine);
            sw.WriteLine(prefix + "}");
            sw.WriteLine();
        }

        public static void Make(Bean bean, StreamWriter sw, string prefix, Project project, bool withUnknown)
        {
            if (Program.isData(bean))
            {
                sw.WriteLine(prefix + "@Override");
                sw.WriteLine(prefix + $"public {bean.FullName}.Data toData() {{");
                sw.WriteLine(prefix + $"    var _d_ = new {bean.FullName}.Data();");
                sw.WriteLine(prefix + $"    _d_.assign(this);");
                sw.WriteLine(prefix + $"    return _d_;");
                sw.WriteLine(prefix + "}");
                sw.WriteLine();
                sw.WriteLine(prefix + "@Override");
                sw.WriteLine(prefix + "public void assign(Zeze.Transaction.Data _o_) {");
                sw.WriteLine(prefix + $"    assign(({bean.FullName}.Data)_o_);");
                sw.WriteLine(prefix + "}");
                sw.WriteLine();
                WriteAssignMethod(bean, sw, prefix, bean.Name + ".Data", "_o_", Mode.BeanFromData,
                    selfGuard: false, emptyMethodSuppress: false, tailLine: withUnknown ? "_unknown_ = null;" : null);
            }
            WriteAssignMethod(bean, sw, prefix, bean.Name, "_o_", Mode.BeanFromBean,
                selfGuard: true, emptyMethodSuppress: false, tailLine: withUnknown ? "_unknown_ = _o_._unknown_;" : null);
        }

        public static void MakeData(Bean bean, StreamWriter sw, string prefix)
        {
            sw.WriteLine(prefix + "@Override");
            if (bean.OnlyData)
            {
                sw.WriteLine(prefix + "public Zeze.Transaction.Bean toBean() {");
                sw.WriteLine(prefix + "    throw new UnsupportedOperationException();");
            }
            else
            {
                sw.WriteLine(prefix + $"public {bean.FullName} toBean() {{");
                sw.WriteLine(prefix + $"    var _b_ = new {bean.FullName}();");
                sw.WriteLine(prefix + $"    _b_.assign(this);");
                sw.WriteLine(prefix + $"    return _b_;");
            }
            sw.WriteLine(prefix + "}");
            sw.WriteLine();

            sw.WriteLine(prefix + "@Override");
            sw.WriteLine(prefix + "public void assign(Zeze.Transaction.Bean _o_) {");
            if (bean.OnlyData)
                sw.WriteLine(prefix + "    throw new UnsupportedOperationException();");
            else
                sw.WriteLine(prefix + $"    assign(({bean.Name})_o_);");
            sw.WriteLine(prefix + "}");
            sw.WriteLine();

            var beanArgMode = bean.OnlyData ? Mode.DataFromData : Mode.DataFromBean;
            WriteAssignMethod(bean, sw, prefix, bean.Name, "_o_", beanArgMode,
                selfGuard: bean.OnlyData, emptyMethodSuppress: true);

            if (!bean.OnlyData)
            {
                WriteAssignMethod(bean, sw, prefix, bean.Name + ".Data", "_o_", Mode.DataFromData,
                    selfGuard: true, emptyMethodSuppress: true);
            }
        }

        public static void MakeRocks(Bean bean, StreamWriter sw, string prefix)
        {
            WriteAssignMethod(bean, sw, prefix, bean.Name, "other", Mode.RocksFromRocks,
                selfGuard: true, emptyMethodSuppress: true);
        }

        public Assign(Variable var, StreamWriter sw, string prefix, Mode mode)
        {
            this.var = var;
            this.sw = sw;
            this.prefix = prefix;
            this.mode = mode;
            param = mode == Mode.RocksFromRocks ? "other" : "_o_";
            transGetter = mode is Mode.BeanFromData or Mode.DataFromData ? var.NamePrivate : var.Getter;
        }

        void AssignValue()
        {
            if (IsDataTarget)
                sw.WriteLine($"{prefix}{var.NamePrivate} = {param}.{transGetter};");
            else
                sw.WriteLine(prefix + var.Setter($"{param}.{transGetter}") + ";");
        }

        public void Visit(TypeBool type) => AssignValue();
        public void Visit(TypeByte type) => AssignValue();
        public void Visit(TypeShort type) => AssignValue();
        public void Visit(TypeInt type) => AssignValue();
        public void Visit(TypeLong type) => AssignValue();
        public void Visit(TypeFloat type) => AssignValue();
        public void Visit(TypeDouble type) => AssignValue();
        public void Visit(TypeBinary type) => AssignValue();
        public void Visit(TypeString type) => AssignValue();
        public void Visit(BeanKey type) => AssignValue();
        public void Visit(TypeQuaternion type) => AssignValue();
        public void Visit(TypeVector2 type) => AssignValue();
        public void Visit(TypeVector2Int type) => AssignValue();
        public void Visit(TypeVector3 type) => AssignValue();
        public void Visit(TypeVector3Int type) => AssignValue();
        public void Visit(TypeVector4 type) => AssignValue();
        public void Visit(TypeDecimal type) => AssignValue();

        public void Visit(TypeList type)
        {
            switch (mode)
            {
                case Mode.BeanFromBean:
                case Mode.RocksFromRocks:
                    sw.WriteLine($"{prefix}{var.NamePrivate}.assign({param}.{var.NamePrivate});");
                    break;
                case Mode.BeanFromData:
                    if (type.ValueType.IsNormalBean || string.IsNullOrEmpty(type.Variable.JavaType))
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate});");
                    else if (type.ValueType.Name.StartsWith("vector"))
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate}.vectorSize(), _o_.{var.NamePrivate}::addAllToVector);");
                    else
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate}.size(), _o_.{var.NamePrivate}::addAllTo);");
                    break;
                case Mode.DataFromBean:
                    sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                    if (type.ValueType.IsNormalBean)
                        sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.toDataList({var.NamePrivate});");
                    else if (!string.IsNullOrEmpty(type.Variable.JavaType))
                    {
                        if (type.ValueType.Name.StartsWith("vector"))
                            sw.WriteLine($"{prefix}{var.NamePrivate}.addAllVector(_o_.{var.NamePrivate}.getList());");
                        else
                            sw.WriteLine($"{prefix}{var.NamePrivate}.addAll(_o_.{var.NamePrivate}.getList());");
                    }
                    else
                        sw.WriteLine($"{prefix}Zeze.Collections.Persistents.copyTo(_o_.{var.NamePrivate}.getList(), {var.NamePrivate});");
                    break;
                case Mode.DataFromData:
                    if (type.ValueType.IsNormalBean)
                    {
                        sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                        sw.WriteLine($"{prefix}{var.NamePrivate}.ensureCapacity(_o_.{var.NamePrivate}.size());");
                        sw.WriteLine($"{prefix}for (int _i_ = 0, _n_ = _o_.{var.NamePrivate}.size(); _i_ < _n_; _i_++)");
                        sw.WriteLine($"{prefix}    {var.NamePrivate}.add(_o_.{var.NamePrivate}.get(_i_).copy());");
                    }
                    else
                    {
                        sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                        sw.WriteLine($"{prefix}{var.NamePrivate}.addAll(_o_.{var.NamePrivate});");
                    }
                    break;
            }
        }

        public void Visit(TypeSet type)
        {
            switch (mode)
            {
                case Mode.BeanFromBean:
                case Mode.RocksFromRocks:
                    sw.WriteLine($"{prefix}{var.NamePrivate}.assign({param}.{var.NamePrivate});");
                    break;
                case Mode.BeanFromData:
                    if (type.ValueType.IsNormalBean)
                    {
                        sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                        sw.WriteLine(prefix + "for (var _e_ : _o_." + var.NamePrivate + ") {");
                        type.ValueType.Accept(new Define("_v_", sw, prefix + "    "));
                        sw.WriteLine(prefix + "    _v_.assign(_e_);");
                        sw.WriteLine(prefix + "    " + var.NamePrivate + ".add(_v_);");
                        sw.WriteLine(prefix + "}");
                    }
                    else if (!string.IsNullOrEmpty(type.Variable.JavaType))
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate}.size(), _o_.{var.NamePrivate}::addAllTo);");
                    else
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate});");
                    break;
                case Mode.DataFromBean:
                    sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                    if (type.ValueType.IsNormalBean)
                    {
                        sw.WriteLine(prefix + "for (var _e_ : _o_." + var.NamePrivate + ") {");
                        type.ValueType.Accept(new javadata.Define("_v_", sw, prefix + "    "));
                        sw.WriteLine(prefix + "    _v_.assign(_e_);");
                        sw.WriteLine(prefix + "    " + var.NamePrivate + ".add(_v_);");
                        sw.WriteLine(prefix + "}");
                    }
                    else
                    {
                        if (!string.IsNullOrEmpty(type.Variable.JavaType))
                            sw.WriteLine($"{prefix}{var.NamePrivate}.ensureCapacity(_o_.{var.NamePrivate}.size());");
                        sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.forEach({var.NamePrivate}::add);");
                    }
                    break;
                case Mode.DataFromData:
                    sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                    if (type.ValueType.IsNormalBean)
                    {
                        sw.WriteLine(prefix + "for (var _e_ : _o_." + var.NamePrivate + ")");
                        sw.WriteLine(prefix + "    " + var.NamePrivate + ".add(_e_.copy());"); // set 里面现在不让放 bean，先这样写吧。
                    }
                    else
                        sw.WriteLine($"{prefix}{var.NamePrivate}.addAll(_o_.{var.NamePrivate});");
                    break;
            }
        }

        void VisitMap(Type valueType, Variable variable, bool isSorted)
        {
            switch (mode)
            {
                case Mode.BeanFromBean:
                case Mode.RocksFromRocks:
                    sw.WriteLine($"{prefix}{var.NamePrivate}.assign({param}.{var.NamePrivate});");
                    break;
                case Mode.BeanFromData:
                    if (valueType.IsNormalBean)
                    {
                        if (!isSorted && !string.IsNullOrEmpty(variable.JavaType))
                        {
                            sw.WriteLine(prefix + var.NamePrivate + ".assignData(_o_." + var.NamePrivate + ".size(), _dst_ -> _o_." + var.NamePrivate + ".foreach((_k_, _d_) -> {");
                            valueType.Accept(new Define("_v_", sw, prefix + "    "));
                            sw.WriteLine(prefix + "    _v_.assign(_d_);");
                            sw.WriteLine(prefix + "    _dst_.put(_k_, _v_);");
                            sw.WriteLine(prefix + "}));");
                        }
                        else
                            sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate});");
                    }
                    else if (!isSorted && !string.IsNullOrEmpty(variable.JavaType))
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate}.size(), _o_.{var.NamePrivate}::putAllTo);");
                    else
                        sw.WriteLine($"{prefix}{var.NamePrivate}.assignData(_o_.{var.NamePrivate});");
                    break;
                case Mode.DataFromBean:
                    sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                    if (!isSorted && !string.IsNullOrEmpty(variable.JavaType))
                        sw.WriteLine($"{prefix}{var.NamePrivate}.ensureCapacity(_o_.{var.NamePrivate}.size());");
                    if (valueType.IsNormalBean)
                    {
                        if (!isSorted && !string.IsNullOrEmpty(variable.JavaType))
                            sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.forEach((_k_, _v_) -> {var.NamePrivate}.put(_k_, _v_.toData()));");
                        else
                            sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.toDataMap({var.NamePrivate});");
                    }
                    else if (isSorted)
                        sw.WriteLine($"{prefix}{var.NamePrivate}.putAll(_o_.{var.NamePrivate}.getMap());");
                    else
                        sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.forEach({var.NamePrivate}::put);");
                    break;
                case Mode.DataFromData:
                    if (valueType.IsNormalBean)
                    {
                        if (!isSorted && !string.IsNullOrEmpty(variable.JavaType))
                        {
                            sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                            sw.WriteLine($"{prefix}{var.NamePrivate}.ensureCapacity(_o_.{var.NamePrivate}.size());");
                            sw.WriteLine($"{prefix}_o_.{var.NamePrivate}.foreach((_k_, _v_) -> {var.NamePrivate}.put(_k_, _v_.copy()));");
                        }
                        else
                        {
                            sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                            sw.WriteLine($"{prefix}if (!_o_.{var.NamePrivate}.isEmpty())");
                            sw.WriteLine($"{prefix}    _o_.{var.NamePrivate}.forEach((_k_, _v_) -> {var.NamePrivate}.put(_k_, _v_.copy()));");
                        }
                    }
                    else
                    {
                        sw.WriteLine(prefix + var.NamePrivate + ".clear();");
                        sw.WriteLine($"{prefix}{var.NamePrivate}.putAll(_o_.{var.NamePrivate});");
                    }
                    break;
            }
        }

        public void Visit(TypeMap type) => VisitMap(type.ValueType, type.Variable, isSorted: false);

        public void Visit(TypeSortedMap type) => VisitMap(type.ValueType, type.Variable, isSorted: true);

        public void Visit(Bean type)
        {
            switch (mode)
            {
                case Mode.BeanFromData:
                    var tmpVarName = "_d_" + var.NamePrivate;
                    type.Accept(new Define(tmpVarName, sw, prefix));
                    sw.WriteLine(prefix + tmpVarName + ".assign(_o_." + var.NamePrivate + ");");
                    sw.WriteLine(prefix + var.NamePrivate + ".setValue(" + tmpVarName + ");");
                    break;
                case Mode.DataFromBean:
                    if (!type.OnlyData)
                        sw.WriteLine(prefix + var.NamePrivate + ".assign(_o_." + var.NamePrivate + ".getValue());");
                    else
                        sw.WriteLine(prefix + var.NamePrivate + ".assign(_o_." + var.NamePrivate + ");");
                    break;
                default:
                    sw.WriteLine($"{prefix}{var.NamePrivate}.assign({param}.{var.NamePrivate});");
                    break;
            }
        }

        public void Visit(TypeDynamic type)
        {
            if (mode == Mode.RocksFromRocks)
                sw.WriteLine(prefix + var.NamePrivate + ".assign(other." + var.Getter + ");");
            else
                sw.WriteLine(prefix + var.NamePrivate + ".assign(_o_." + var.NamePrivate + ");");
        }

        public void Visit(TypeGTable type)
        {
            if (mode == Mode.BeanFromData)
            {
                var tmpVarName = "_d_" + var.NamePrivate;
                type.Accept(new Define(tmpVarName, sw, prefix));
                sw.WriteLine(prefix + tmpVarName + ".assign(_o_." + var.NamePrivate + ");");
                sw.WriteLine(prefix + var.NamePrivate + ".setValue(" + tmpVarName + ");");
            }
            else if (mode == Mode.BeanFromBean)
            {
                sw.WriteLine(prefix + var.NamePrivate + ".assign(_o_." + var.NamePrivate + ");");
            }
        }
    }
}
