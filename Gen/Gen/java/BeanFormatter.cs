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

        // 静态 Meta 供构造器复用。
        private void GenCollectionMetaDefine(StreamWriter sw, string prefix, Variable var)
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
            }
            else if (vt is TypeMap map)
                GenMapMeta(map.KeyType, map.ValueType, "Map");
            else if (vt is TypeSortedMap sortedMap)
                GenMapMeta(sortedMap.KeyType, sortedMap.ValueType, "SortedMap");
            else if (vt is TypeGTable gtable)
            {
                string factory = $"factory{varName}";
                string rowKey = BoxingName.GetBoxingName(gtable.RowKeyType);
                string colKey = BoxingName.GetBoxingName(gtable.ColKeyType);
                string value = BoxingName.GetBoxingName(gtable.ValueType);
                if (gtable.ValueType.IsNormalBean)
                {
                    string valueReadOnly = TypeName.GetReadOnlyName(gtable.ValueType);
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.GTable.GTable2.Factory<{rowKey}, {colKey}, {value}, {valueReadOnly}> {factory}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.GTable.GTable2.getFactory({rowKey}.class, {colKey}.class, {value}.class);");
                    sw.WriteLine();
                }
                else
                {
                    sw.WriteLine($"{prefix}private static final Zeze.Transaction.GTable.GTable1.Factory<{rowKey}, {colKey}, {value}> {factory}");
                    sw.WriteLine($"{prefix}        = Zeze.Transaction.GTable.GTable1.getFactory({rowKey}.class, {colKey}.class, {value}.class);");
                    sw.WriteLine();
                }
            }
        }

        private void GenDynamicBeanClass(StreamWriter sw, string prefix, Variable var, TypeDynamic type)
        {
            if (var.VariableType is TypeDynamic)
            {
                foreach (var real in type.RealBeans)
                {
                    sw.WriteLine();
                    sw.WriteLine($"{prefix}public static final long DynamicTypeId_{var.NameUpper1}_{real.Value.Space.Path("_", real.Value.Name)} = {real.Key}L;");
                }
            }
            sw.WriteLine();
            sw.WriteLine($"{prefix}public static final class DynamicBean_{var.Name} extends Zeze.Transaction.DynamicBean.Typed<DynamicBean_{var.Name}> {{");
            var inner = prefix + "    ";
            sw.WriteLine($"{inner}public DynamicBean_{var.Name}() {{");
            sw.WriteLine($"{inner}    super({var.Id});");
            sw.WriteLine($"{inner}}}");
            sw.WriteLine();
            sw.WriteLine($"{inner}private DynamicBean_{var.Name}(Zeze.Transaction.Bean value, long typeId) {{");
            sw.WriteLine($"{inner}    super({var.Id}, value, typeId);");
            sw.WriteLine($"{inner}}}");
            sw.WriteLine();
            sw.WriteLine($"{inner}@Override");
            sw.WriteLine($"{inner}protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value, long typeId) {{");
            sw.WriteLine($"{inner}    return new DynamicBean_{var.Name}(value, typeId);");
            sw.WriteLine($"{inner}}}");
            sw.WriteLine();
            DynamicMapping.Write(sw, inner, type, isData: false);
            sw.WriteLine();
            sw.WriteLine($"{inner}@Override");
            sw.WriteLine($"{inner}protected Zeze.Transaction.DynamicBean createEmpty() {{");
            sw.WriteLine($"{inner}    return new DynamicBean_{var.Name}();");
            sw.WriteLine($"{inner}}}");
            if (Program.isData(bean) && !bean.OnlyData && var.VariableType is not TypeGTable)
            {
                sw.WriteLine();
                sw.WriteLine($"{inner}@Override");
                sw.WriteLine($"{inner}public Data.DynamicData_{var.Name} toData() {{");
                sw.WriteLine($"{inner}    var _d_ = new Data.DynamicData_{var.Name}();");
                sw.WriteLine($"{inner}    _d_.assign(this);");
                sw.WriteLine($"{inner}    return _d_;");
                sw.WriteLine($"{inner}}}");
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

                var dynamicType = DynamicMapping.GetType(vt);
                if (dynamicType != null)
                    GenDynamicBeanClass(sw, "    ", v, dynamicType);
                bool collection = vt.IsCollection || vt is TypeGTable;
                if (collection)
                    GenCollectionMetaDefine(sw, "    ", v);
                addBlankLine = dynamicType == null && !collection;
            }
            if (addBlankLine)
                sw.WriteLine();

            Property.Make(bean, sw, "    ");
            Construct.Make(bean, sw, "    ");
            Reset.Make(bean, sw, "    ", false, bean.Base == "");
            Assign.Make(bean, sw, "    ", project, bean.Base == "");
            // Copy
            var copyConstructor = Construct.MakeCopy(bean, sw, "    ", bean.Base == "");
            sw.WriteLine("    public " + bean.Name + " copyIfManaged() {");
            sw.WriteLine("        return isManaged() ? copy() : this;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public " + bean.Name + " copy() {");
            if (copyConstructor)
                sw.WriteLine($"        return new {bean.Name}(this);");
            else
            {
                sw.WriteLine("        var _c_ = new " + bean.Name + "();");
                sw.WriteLine("        _c_.assign(this);");
                sw.WriteLine("        return _c_;");
            }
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
            ApplyDelta.Make(bean, sw, "    ");
            DecodeResultSet.Make(bean, sw, "    ");
            EncodeSQLStatement.Make(bean, sw, "    ");
            GenVariables(bean, sw, "    ");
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
