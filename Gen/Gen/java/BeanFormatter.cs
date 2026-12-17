using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using Zeze.Gen.Types;
using Enum = Zeze.Gen.Types.Enum;
using Type = Zeze.Gen.Types.Type;

namespace Zeze.Gen.java
{
    public class BeanFormatter
    {
        readonly Bean bean;

        public BeanFormatter(Bean bean)
        {
            this.bean = bean;
        }

        public void MakeRedirectResult(string baseDir, Project project)
        {
            using StreamWriter sw = bean.Space.OpenWriter(baseDir, bean.Name + ".java");
            if (sw == null)
                return;

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + bean.Space.Path() + ";");
            sw.WriteLine();
            if (bean.Comment.Length > 0)
                sw.WriteLine(bean.Comment);
            sw.WriteLine($"public class {bean.Name} extends Zeze.Arch.RedirectResult {{");
            foreach (var v in bean.Variables)
            {
                sw.WriteLine($"    public {TypeName.GetName(v.VariableType)} {v.Name};{v.Comment}");
            }
            sw.WriteLine();
            ConstructRedirectResult.Make(bean, sw, "    ");
            sw.WriteLine("}");
        }

        public void MakeReadOnly(string baseDir)
        {
            using StreamWriter sw = bean.Space.OpenWriter(baseDir, bean.Name + "ReadOnly.java");
            if (sw == null)
                return;

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + bean.Space.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import org.jspecify.annotations.Nullable;");
            sw.WriteLine("import Zeze.Transaction.TableKey;");
            sw.WriteLine();
            if (bean.Comment.Length > 0)
                sw.WriteLine(bean.Comment);
            sw.WriteLine($"public interface {bean.Name}ReadOnly {{");
            PropertyReadOnly.Make(bean, sw, "    ");
            sw.WriteLine("}");
        }

        public void Make(string baseDir, Project project)
        {
            JSpecify.GenPackageInfo(bean.Space, baseDir);

            if (bean.RedirectResult)
            {
                MakeRedirectResult(baseDir, project);
                return;
            }

            if (!Program.isOnlyData(bean))
                MakeReadOnly(baseDir);

            using StreamWriter sw = bean.Space.OpenWriter(baseDir, bean.Name + ".java");
            if (sw == null)
                return;

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + bean.Space.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import Zeze.Serialize.ByteBuffer;");
            sw.WriteLine("import Zeze.Serialize.IByteBuffer;");
            if (JSpecify.BeanNeedsNullableImport(bean))
                sw.WriteLine(JSpecify.NullableImport);
            sw.WriteLine();
            if (Program.isOnlyData(bean))
                new javadata.BeanFormatter(bean).Make(sw, bean.Name);
            else
            {
                if (bean.Comment.Length > 0)
                    sw.WriteLine(bean.Comment);
                var extraSuppress1 = bean.GenEquals ? "" : "\"EqualsAndHashcode\", ";
                var extraSuppress2 = Program.isData(bean) ? ", \"UnnecessarilyQualifiedInnerClassAccess\"" : "";
                var extraSuppress3 = bean.Interface == "" ? "" : ", \"override\"";
                sw.WriteLine($"@SuppressWarnings({{{extraSuppress1}\"ConstantConditions\", \"ConstantValue\", \"RedundantIfStatement\", \"RedundantSuppression\", \"SuspiciousNameCombination\", \"SwitchStatementWithTooFewBranches\"{extraSuppress2}, \"UnusedAssignment\"{extraSuppress3}}})");
                var final = bean.Extendable ? "" : "final ";
                var extraInterface = bean.Interface == "" ? "" : ", " + bean.Interface;
                sw.WriteLine($"public {final}class {bean.Name} extends Zeze.Transaction.Bean implements {bean.Name}ReadOnly{extraInterface} {{");
                WriteDefine(sw, project);
                if (Program.isData(bean))
                {
                    sw.WriteLine();
                    new javadata.BeanFormatter(bean).Make(sw, "Data");
                }
                sw.WriteLine("}");
            }
        }

        string GetAndCreateDynamicBean(string beanName, int varId, TypeDynamic type)
        {
            if (string.IsNullOrEmpty(type.DynamicParams.CreateBeanFromSpecialTypeId)) // 判断一个就够了。
            {
                return $"{beanName}::getSpecialTypeIdFromBean_{varId}, " +
                       $"{beanName}::createBeanFromSpecialTypeId_{varId}";
            }
            return $"{type.DynamicParams.GetSpecialTypeIdFromBean}, " +
                   $"{type.DynamicParams.CreateBeanFromSpecialTypeId}";
        }

        internal static void AddLogMeta(List<string> logMetas, HashSet<string> seenLogMetas, string key, string expr)
        {
            if (seenLogMetas.Add(key))
                logMetas.Add(expr);
        }

        // 静态 Meta 供构造器复用。声明时收集并按类型去重注册表达式，避免生成 registerLogs 时再次推导字段名。
        private void GenCollectionMetaDefine(StreamWriter sw, string prefix, Variable var,
                                             List<string> logMetas, HashSet<string> seenLogMetas)
        {
            Type vt = var.VariableType;
            string varName = var.NamePrivate;

            void GenMapMeta(Type keyType, Type valueType, string family)
            {
                string key = BoxingName.GetBoxingName(keyType);
                string value = BoxingName.GetBoxingName(valueType);
                string metaClass = family + (valueType.IsNormalBean ? "2Meta" : "1Meta");
                string meta = $"meta2{varName}";
                sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.{metaClass}<{key}, {value}> {meta}");
                sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.{metaClass}.get({key}.class, {value}.class);");
                sw.WriteLine();
                AddLogMeta(logMetas, seenLogMetas, $"{metaClass}:{key},{value}", meta);
            }

            if (vt is TypeCollection collection)
            {
                string value = BoxingName.GetBoxingName(collection.ValueType);
                string metaClass = vt is TypeSet ? "Set1Meta"
                        : collection.ValueType.IsNormalBean ? "List2Meta" : "List1Meta";
                string meta = $"meta1{varName}";
                sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.{metaClass}<{value}> {meta}");
                sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.{metaClass}.get({value}.class);");
                sw.WriteLine();
                AddLogMeta(logMetas, seenLogMetas, $"{metaClass}:{value}", meta);
            }
            else if (vt is TypeMap map)
                GenMapMeta(map.KeyType, map.ValueType, "Map");
            else if (vt is TypeSortedMap sortedMap)
                GenMapMeta(sortedMap.KeyType, sortedMap.ValueType, "SortedMap");
            else if (vt is TypeGTable gtable)
            {
                string factory = $"factory{varName}";
                if (gtable.ValueType is TypeDynamic)
                    throw new Exception("gtable dynamic must go GenDynamicSpecialMethod (dispatch bug?): " + varName);
                string rowKey = BoxingName.GetBoxingName(gtable.RowKeyType);
                string colKey = BoxingName.GetBoxingName(gtable.ColKeyType);
                string value = BoxingName.GetBoxingName(gtable.ValueType);
                if (gtable.ValueType.IsNormalBean)
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.GTable.GTable2.Factory<{rowKey}, {colKey}, {value}, {value}ReadOnly> {factory}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.GTable.GTable2.getFactory({rowKey}.class, {colKey}.class, {value}.class);");
                    sw.WriteLine();
                    AddLogMeta(logMetas, seenLogMetas, $"GTable2:{rowKey},{colKey},{value}", $"{factory}.getPmapMeta()");
                    AddLogMeta(logMetas, seenLogMetas, $"Map2Meta:{colKey},{value}", $"{factory}.getBmapMeta()");
                }
                else
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.GTable.GTable1.Factory<{rowKey}, {colKey}, {value}> {factory}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.GTable.GTable1.getFactory({rowKey}.class, {colKey}.class, {value}.class);");
                    sw.WriteLine();
                    AddLogMeta(logMetas, seenLogMetas, $"GTable1:{rowKey},{colKey},{value}", $"{factory}.getPmapMeta()");
                    AddLogMeta(logMetas, seenLogMetas, $"Map1Meta:{colKey},{value}", $"{factory}.getBmapMeta()");
                }
            }
            else if (vt is Bean) // CollOne 构造需要 Meta，子 Bean 在 enter 时注册自己的 LogOne。
            {
                string value = TypeName.GetName(vt);
                sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.LogOneMeta<{value}> meta1{varName}");
                sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.LogOneMeta.get({value}.class);");
                sw.WriteLine();
            }
        }

        private void GenDynamicSpecialMethod(StreamWriter sw, string prefix, Variable var, TypeDynamic type,
                                             List<string> logMetas, HashSet<string> seenLogMetas)
        {
            var field = $"dynamicField{var.NamePrivate}";
            // 动态集合（含 GTable 两层）的解码器只随字段注册。
            AddLogMeta(logMetas, seenLogMetas, $"DynamicField:{var.Id}", field);
            sw.WriteLine($"{prefix}private static final Zeze.Transaction.DynamicField {field}");
            sw.WriteLine($"{prefix}        = Zeze.Transaction.DynamicField.declare({bean.Name}.class, TYPEID, {var.Id}, {GetAndCreateDynamicBean(bean.Name, var.Id, type)});");
            if (var.VariableType is TypeDynamic)
            {
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine();
                    sw.WriteLine($"{prefix}public static final long DynamicTypeId_{var.NameUpper1}_{real.Value.Space.Path("_", real.Value.Name)} = {real.Key}L;");
                }
            }
            else
            {
                var vt = var.VariableType;
                // meta声明与字段声明贴成一组（空行在其后，由下方统一发），与GenCollectionMetaDefine约定一致。
                if (vt is TypeCollection)
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.List2Meta<Zeze.Transaction.DynamicBean> meta1{var.NamePrivate}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.List2Meta.createDynamic({field});");
                }
                else if (vt is TypeMap map)
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.Map2Meta<{BoxingName.GetBoxingName(map.KeyType)}, Zeze.Transaction.DynamicBean> meta2{var.NamePrivate}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.Map2Meta.createDynamic({BoxingName.GetBoxingName(map.KeyType)}.class, {field});");
                }
                else if (vt is TypeSortedMap smap)
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.Collections.SortedMap2Meta<{BoxingName.GetBoxingName(smap.KeyType)}, Zeze.Transaction.DynamicBean> meta2{var.NamePrivate}");
                    // sortedmap 必须用 SortedMap2Meta.createDynamic（sortedMap2 家族哈希），
                    // 与 PSortedMap2 动态构造器及读端注册对称；用 map2 家族会 typeId 永不匹配（FND3-04）。
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.Collections.SortedMap2Meta.createDynamic({BoxingName.GetBoxingName(smap.KeyType)}.class, {field});");
                }
                else if (vt is TypeGTable gtable)
                {
                    // gtable dynamic：外层必须走GTable2四参getFactory（FND8-33 A1——三参版对
                    // DynamicBean指名拒绝）。工厂按变量成对不进按类缓存（FND8-33等价契约），
                    // 静态常量化只是每类加载一次的持有点。内层bmapMeta由getFactory内部
                    // createDynamic按get/create构建，值DYNAMIC编码自描述（mapKey机制走
                    // DynamicBean自带覆写，RealBeans无需MapKeyTypes）。
                    string rowKey = BoxingName.GetBoxingName(gtable.RowKeyType);
                    string colKey = BoxingName.GetBoxingName(gtable.ColKeyType);
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.GTable.GTable2.Factory<{rowKey}, {colKey}, Zeze.Transaction.DynamicBean, Zeze.Transaction.DynamicBeanReadOnly> factory{var.NamePrivate}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.GTable.GTable2.getFactory({rowKey}.class, {colKey}.class, {field});");
                }
            }
            sw.WriteLine();
            sw.WriteLine($"{prefix}public static Zeze.Transaction.DynamicBean newDynamicBean_{var.NameUpper1}() {{");
            sw.WriteLine($"{prefix}    return new Zeze.Transaction.DynamicBean({field});");
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
            sw.WriteLine($"{prefix}public static long getSpecialTypeIdFromBean_{var.Id}(Zeze.Transaction.Bean _b_) {{");
            if (string.IsNullOrEmpty(type.DynamicParams.GetSpecialTypeIdFromBean))
            {
                // 根据配置的实际类型生成switch。
                sw.WriteLine($"{prefix}    var _t_ = _b_.typeId();");
                sw.WriteLine($"{prefix}    if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)");
                sw.WriteLine($"{prefix}        return Zeze.Transaction.EmptyBean.TYPEID;");
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine($"{prefix}    if (_t_ == {real.Value.TypeId}L)");
                    sw.WriteLine($"{prefix}        return {real.Key}L; // {real.Value.FullName}");
                }
                sw.WriteLine($"{prefix}    throw new UnsupportedOperationException(\"Unknown Bean! dynamic@{((Bean)var.Bean).FullName}:{var.Name}:\" + _t_);");
            }
            else
            {
                // 转发给全局静态（static）函数。
                sw.WriteLine($"{prefix}    return {type.DynamicParams.GetSpecialTypeIdFromBean.Replace("::", ".")}(_b_);");
            }
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
            // 兜底 return null 只存在于按配置生成 switch 的变体；转发变体的可空性跟随目标方法自身契约。
            var factoryReturn = string.IsNullOrEmpty(type.DynamicParams.CreateBeanFromSpecialTypeId)
                ? "Zeze.Transaction.@Nullable Bean"
                : "Zeze.Transaction.Bean";
            sw.WriteLine($"{prefix}public static {factoryReturn} createBeanFromSpecialTypeId_{var.Id}(long _t_) {{");
            //sw.WriteLine($"{prefix}    case Zeze.Transaction.EmptyBean.TYPEID: return new Zeze.Transaction.EmptyBean();");
            if (string.IsNullOrEmpty(type.DynamicParams.CreateBeanFromSpecialTypeId))
            {
                // 根据配置的实际类型生成switch。
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine($"{prefix}    if (_t_ == {real.Key}L)");
                    sw.WriteLine($"{prefix}        return new {real.Value.FullName}();");
                }
                sw.WriteLine($"{prefix}    if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)");
                sw.WriteLine($"{prefix}        return new Zeze.Transaction.EmptyBean();");
                sw.WriteLine($"{prefix}    return null;");
            }
            else
            {
                // 转发给全局静态（static）函数。
                sw.WriteLine($"{prefix}    return {type.DynamicParams.CreateBeanFromSpecialTypeId.Replace("::", ".")}(_t_);");
            }
            sw.WriteLine($"{prefix}}}");
            sw.WriteLine();
        }

        public void WriteDefine(StreamWriter sw, Project project)
        {
            if (bean.CustomTypeId)
                throw new Exception("custom TypeId is NOT allowed for java: " + bean.Name);
            sw.WriteLine("    public static final long TYPEID = " + bean.TypeId + "L;");
            sw.WriteLine();
            // declare enums
            foreach (Enum e in bean.Enums)
            {
                sw.WriteLine($"    public static final {TypeName.GetName(Type.Compile(e.Type))} " + e.Name + " = " + e.Value + ";" + e.Comment);
            }
            if (bean.Enums.Count > 0)
            {
                sw.WriteLine();
            }

            // declare variables
            var logMetas = new List<string>();
            var seenLogMetas = new HashSet<string>(StringComparer.Ordinal);
            bool addBlankLine = false;
            foreach (Variable v in bean.Variables)
            {
                Type vt = v.VariableType;
                string final = vt is TypeCollection
                               || vt is TypeMap
                               || vt is TypeSortedMap
                               || vt is Bean
                               || vt is TypeDynamic
                               || vt is TypeGTable
                    // || vt is TypeVector2
                    // || vt is TypeVector2Int
                    // || vt is TypeVector3
                    // || vt is TypeVector3Int
                    // || vt is TypeVector4
                    // || vt is TypeQuaternion
                    ? "final "
                    : "";

                if (vt is Bean)
                    sw.WriteLine($"    private {final}Zeze.Transaction.Collections.CollOne<{TypeName.GetName(vt)}> {v.NamePrivate};{v.Comment}");
                else
                    sw.WriteLine($"    private {final}{TypeName.GetName(vt)} {v.NamePrivate};{v.Comment}");

                // ReadOnlyMap
                /*
                if (vt is TypeMap pmap)
                {
                    var key = TypeName.GetName(pmap.KeyType);
                    var value = pmap.ValueType.IsNormalBean
                        ? TypeName.GetName(pmap.ValueType) + "ReadOnly"
                        : TypeName.GetName(pmap.ValueType);
                    var readonlyTypeName = $"Zeze.Transaction.Collections.CollMapReadOnly<{key},{value},{TypeName.GetName(pmap.ValueType)}>";
                    sw.WriteLine($"        private {readonlyTypeName} {v.NamePrivate}ReadOnly;");
                }
                */
                addBlankLine = false;
                var valueType = vt switch
                {
                    TypeMap map => map.ValueType,
                    TypeSortedMap sorted => sorted.ValueType,
                    TypeCollection coll => coll.ValueType,
                    TypeGTable grid => grid.ValueType,
                    _ => vt
                };
                if (valueType is TypeDynamic dynamicType)
                    GenDynamicSpecialMethod(sw, "    ", v, dynamicType, logMetas, seenLogMetas);
                else if (vt is TypeCollection or TypeMap or TypeSortedMap or TypeGTable or Bean)
                    GenCollectionMetaDefine(sw, "    ", v, logMetas, seenLogMetas);
                else
                    addBlankLine = true;
            }
            if (addBlankLine)
                sw.WriteLine();

            Property.Make(bean, sw, "    ", logMetas, seenLogMetas);
            Construct.Make(bean, sw, "    ");
            Reset.Make(bean, sw, "    ", false, bean.Base == "");
            Assign.Make(bean, sw, "    ", project, bean.Base == "");
            // Copy
            sw.WriteLine("    public " + bean.Name + " copyIfManaged() {");
            sw.WriteLine("        return isManaged() ? copy() : this;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public " + bean.Name + " copy() {");
            sw.WriteLine("        var _c_ = new " + bean.Name + "();");
            sw.WriteLine("        _c_.assign(this);");
            sw.WriteLine("        return _c_;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine($"    public static void swap({bean.Name} _a_, {bean.Name} _b_) {{");
            sw.WriteLine($"        var _s_ = _a_.copy();");
            sw.WriteLine("        _a_.assign(_b_);");
            sw.WriteLine("        _b_.assign(_s_);");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public long typeId() {");
            sw.WriteLine("        return TYPEID;");
            sw.WriteLine("    }");
            sw.WriteLine();
            // Log.Make(bean, sw, "    ");
            Tostring.Make(bean, sw, "    ", false);
            Encode.Make(bean, sw, "    ", bean.Base == "");
            Decode.Make(bean, sw, "    ", bean.Base == "");
            Equal.Make(bean, sw, "    ", false); // Java 的 Bean 比较需要此方法
            if (bean.GenEquals)
                HashCode.Make(bean, sw, "    ", false);
            sw.WriteLine();
            InitChildrenTableKey.Make(bean, sw, "    ");
            // InitChildrenTableKey.MakeReset(bean, sw, "    ");
            NegativeCheck.Make(bean, sw, "    ");
            FollowerApply.Make(bean, sw, "    ");
            DecodeResultSet.Make(bean, sw, "    ");
            EncodeSQLStatement.Make(bean, sw, "    ");
            GenLogSchema(sw, logMetas);
            GenVariables(bean, sw, "    ");
        }

        // 只声明直接依赖，注册上下文负责处理递归和跨表共享。
        private void GenLogSchema(StreamWriter sw, List<string> logMetas)
        {
            sw.WriteLine();
            sw.WriteLine("    public static void registerLogs(Zeze.Transaction.LogRegistration _r_) {");
            sw.WriteLine($"        if (!_r_.enter({bean.Name}.class))");
            sw.WriteLine("            return;");
            foreach (var meta in logMetas)
                sw.WriteLine($"        _r_.register({meta});");
            var dependencies = new HashSet<Type>();
            foreach (var v in bean.Variables)
                v.VariableType.DependsIncludesNoRecursive(dependencies);
            foreach (var dep in dependencies.OfType<Bean>().Where(t => t != bean)
                         .OrderBy(t => TypeName.GetName(t), StringComparer.Ordinal))
                WriteLogDependency(sw, dep);
            sw.WriteLine("    }");
        }

        internal static void WriteLogDependency(StreamWriter sw, Bean type)
        {
            var name = TypeName.GetName(type);
            if (type is External)
                sw.WriteLine($"        _r_.includeBean({name}.class);");
            else
                sw.WriteLine($"        {name}.registerLogs(_r_);");
        }

        public void GenVariables(Bean bean, StreamWriter sw, string prefix)
        {
            if (bean.VariablesIdOrder.Count > 0)
            {
                sw.WriteLine();
                sw.WriteLine($"{prefix}@Override");
                sw.WriteLine($"{prefix}public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {{");
                sw.WriteLine($"{prefix}    var _v_ = super.variables();");
                foreach (var v in bean.VariablesIdOrder)
                {
                    string type = v.Type;
                    string key = v.Key;
                    string value = v.Value;

                    var vType = v.VariableType;
                    type = Variable.GetTypeFullName(vType);
                    if (vType.IsCollection)
                    {
                        if (vType is TypeMap map)
                        {
                            key = Variable.GetTypeFullName(map.KeyType);
                            value = Variable.GetTypeFullName(map.ValueType);
                        }
                        else if (vType is TypeSortedMap smap)
                        {
                            key = Variable.GetTypeFullName(smap.KeyType);
                            value = Variable.GetTypeFullName(smap.ValueType);
                        }
                        else if (vType is TypeList list)
                        {
                            value = Variable.GetTypeFullName(list.ValueType);
                        }
                        else if (vType is TypeSet set)
                        {
                            value = Variable.GetTypeFullName(set.ValueType);
                        }
                    }
                    else if (vType is TypeGTable table)
                    {
                        key = $"{Variable.GetTypeFullName(table.RowKeyType)},{Variable.GetTypeFullName(table.ColKeyType)}";
                        value = Variable.GetTypeFullName(table.ValueType);
                    }
                    else if (vType is TypeDynamic dynamic)
                    {
                        // 保留 variables() 的动态类型名称列表，供字段元信息查询使用。
                        value = string.Join(",", dynamic.RealBeans.Values.Select(b => b.FullName));
                    }
                    sw.WriteLine($"{prefix}    _v_.add(new Zeze.Transaction.VariableMeta({v.Id}, \"{v.Name}\", \"{type}\", \"{key}\", \"{value}\"));");
                }
                sw.WriteLine($"{prefix}    return _v_;");
                sw.WriteLine($"{prefix}}}");
            }
        }
    }
}
