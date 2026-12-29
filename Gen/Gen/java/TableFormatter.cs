using System.Collections.Generic;
using System.IO;
using Zeze.Gen.Types;

namespace Zeze.Gen.java
{
    public class TableFormatter
    {
        readonly Table table;
        readonly string genDir;

        public TableFormatter(Table table, string genDir)
        {
            this.table = table;
            this.genDir = genDir;
        }

        public void Make()
        {
            JSpecify.GenPackageInfo(table.Space, genDir);

            using StreamWriter sw = table.Space.OpenWriter(genDir, table.Name + ".java");
            if (sw == null)
                return;

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + table.Space.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import Zeze.Serialize.ByteBuffer;");
            sw.WriteLine("import Zeze.Transaction.TableX;");
            sw.WriteLine("import Zeze.Transaction.TableReadOnly;");
            sw.WriteLine("import org.jspecify.annotations.Nullable;");
            sw.WriteLine();
            string value = TypeName.GetName(table.ValueType);
            if (value.Substring(0, value.LastIndexOf('.')) != table.Space.Path())
                sw.WriteLine("import " + value + "ReadOnly;");
            string keyboxing = BoxingName.GetBoxingName(table.KeyType);
            if (table.Comment.Length > 0)
                sw.WriteLine(table.Comment);
            sw.WriteLine("@SuppressWarnings({\"ConstantConditions\", \"ConstantValue\", \"DuplicateBranchesInSwitch\", \"RedundantSuppression\"})");
            sw.WriteLine("public final class " + table.Name + $" extends TableX<{keyboxing}, {value}>");
            sw.WriteLine($"        implements TableReadOnly<{keyboxing}, {value}, {value}ReadOnly> {{");
            if (Schemas.ProvidesSchema(table))
                Schemas.WriteTableSchema(sw, table);
            string keyCheckModeExpr = null;
            string beanKeyCheckExpr = null;
            ResolveKeyCheck(out keyCheckModeExpr, out beanKeyCheckExpr);
            sw.WriteLine("    public " + table.Name + "() {");
            sw.WriteLine(keyCheckModeExpr != null
                ? $"        super({table.Id}, \"{table.Space.Path("_", table.Name)}\", null, {keyCheckModeExpr});"
                : $"        super({table.Id}, \"{table.Space.Path("_", table.Name)}\");");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    public " + table.Name + "(String _s_) {");
            sw.WriteLine(keyCheckModeExpr != null
                ? $"        super({table.Id}, \"{table.Space.Path("_", table.Name)}\", _s_, {keyCheckModeExpr});"
                : $"        super({table.Id}, \"{table.Space.Path("_", table.Name)}\", _s_);");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine($"    public Class<{BoxingName.GetBoxingName(table.KeyType)}> getKeyClass() {{");
            sw.WriteLine($"        return {BoxingName.GetBoxingName(table.KeyType)}.class;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine($"    public Class<{TypeName.GetName(table.ValueType)}> getValueClass() {{");
            sw.WriteLine($"        return {TypeName.GetName(table.ValueType)}.class;");
            sw.WriteLine("    }");
            if (table.IsMemory) // 需要保证基类返回false
            {
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine("    public boolean isMemory() {");
                sw.WriteLine("        return true;");
                sw.WriteLine("    }");
            }
            if (table.IsAutoKey) // 需要保证基类返回false
            {
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine("    public boolean isAutoKey() {");
                sw.WriteLine("        return true;");
                sw.WriteLine("    }");
            }
            if (table.IsRelationalMapping) // 需要保证基类返回false
            {
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine("    public boolean isRelationalMapping() {");
                sw.WriteLine("        return true;");
                sw.WriteLine("    }");
            }
            sw.WriteLine();
            foreach (var v in ((Types.Bean)table.ValueType).Variables)
                sw.WriteLine("    public static final int VAR_" + v.Name + " = " + v.Id + ";");
            sw.WriteLine();
            if (table.IsAutoKey)
            {
                sw.WriteLine("    public long insert(" + value + " _v_) {");
                sw.WriteLine("        //noinspection DataFlowIssue");
                sw.WriteLine("        long _k_ = getAutoKey().next();");
                sw.WriteLine("        insert(_k_, _v_);");
                sw.WriteLine("        return _k_;");
                sw.WriteLine("    }");
                sw.WriteLine();
            }
            if (table.IsAutoKeyRandom)
            {
                sw.WriteLine("    public Zeze.Net.Binary insert(" + value + " _v_) {");
                sw.WriteLine("        var _k_ = Zeze.Util.Random.nextBinary(16);");
                sw.WriteLine("        while (!tryAdd(_k_, _v_))");
                sw.WriteLine("            _k_ = Zeze.Util.Random.nextBinary(16);");
                sw.WriteLine("        return _k_;");
                sw.WriteLine("    }");
                sw.WriteLine();
            }
            sw.WriteLine("    @Override");
            sw.WriteLine("    public " + keyboxing + " decodeKey(ByteBuffer _os_) {");
            if (table.KeyType is BeanKey)
                sw.WriteLine($"        return {keyboxing}.readFrom(_os_);");
            else
            {
                table.KeyType.Accept(new Define("_v_", sw, "        "));
                table.KeyType.Accept(new Decode("_v_", -1, "_os_", sw, "        "));
                sw.WriteLine("        return _v_;");
            }
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public ByteBuffer encodeKey(" + keyboxing + " _v_) {");
            switch (table.KeyType)
            {
                case TypeBool:
                    sw.WriteLine("        return ByteBuffer.encodeBool(_v_);");
                    break;
                case TypeByte:
                case TypeShort:
                case TypeInt:
                    sw.WriteLine("        return ByteBuffer.encodeInt(_v_);");
                    break;
                case TypeLong:
                    sw.WriteLine("        return ByteBuffer.encodeLong(_v_);");
                    break;
                case TypeString:
                    sw.WriteLine("        return ByteBuffer.encodeString(_v_);");
                    break;
                case TypeBinary:
                    sw.WriteLine("        return ByteBuffer.encodeBinary(_v_);");
                    break;
                case BeanKey:
                    sw.WriteLine("        return ByteBuffer.encode(_v_);");
                    break;
                default:
                    sw.WriteLine("        ByteBuffer _os_ = ByteBuffer.Allocate(16);");
                    table.KeyType.Accept(new Encode(null, "_v_", -1, "_os_", sw, "        ", true));
                    sw.WriteLine("        return _os_;");
                    break;
            }
            sw.WriteLine("    }");
            if (beanKeyCheckExpr != null)
            {
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine($"    protected void checkCustomKeyLength(String _t_, {keyboxing} _k_) {{");
                sw.WriteLine($"        if ({beanKeyCheckExpr} > Zeze.Transaction.Database.eMaxKeyLength)");
                sw.WriteLine("            super.checkCustomKeyLength(_t_, _k_);");
                sw.WriteLine("    }");
            }
            sw.WriteLine();

            sw.WriteLine("    @Override");
            sw.WriteLine("    public " + keyboxing + " decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {");
            if (table.KeyType.IsBean)
                sw.WriteLine("        var _p_ = new java.util.ArrayList<String>();");
            var hasParentName = new bool[1];
            if (table.KeyType is BeanKey)
                sw.WriteLine($"        {keyboxing} _v_;");
            else
                table.KeyType.Accept(new Define("_v_", sw, "        "));
            table.KeyType.Accept(new DecodeResultSet("__key", "_v_", -1, "_s_", sw, "        ", hasParentName, true));
            sw.WriteLine("        return _v_;");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, " + keyboxing + " _v_) {");
            if (table.KeyType.IsBean)
                sw.WriteLine("        var _p_ = new java.util.ArrayList<String>();");
            var hasParentName2 = new bool[1];
            table.KeyType.Accept(new EncodeSQLStatement("__key", null, "_v_", -1, "_s_", sw, "        ", hasParentName2, true));
            sw.WriteLine("    }");
            sw.WriteLine();

            sw.WriteLine("    @Override");
            sw.WriteLine($"    public {value} newValue() {{");
            sw.WriteLine($"        return new {value}();");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    @Override");
            // import {value}ReadOnly 后用简单名前缀注解（限定名前缀写法 javac 非法）。
            sw.WriteLine($"    public @Nullable {value.Substring(value.LastIndexOf('.') + 1)}ReadOnly getReadOnly({keyboxing} _k_) {{");
            sw.WriteLine($"        return get(_k_);");
            sw.WriteLine("    }");
            //sw.WriteLine();
            //CreateChangeVariableCollector.Make(sw, "    ", (Types.Bean)table.ValueType);
            sw.WriteLine("}");
        }

        private void ResolveKeyCheck(out string keyCheckModeExpr, out string beanKeyCheckExpr)
        {
            keyCheckModeExpr = null;
            beanKeyCheckExpr = null;
            switch (table.KeyType)
            {
                case TypeBool:
                    keyCheckModeExpr = "fixedKeyCheckMode(1)";
                    break;
                case TypeByte:
                    keyCheckModeExpr = "fixedKeyCheckMode(2)";
                    break;
                case TypeShort:
                    keyCheckModeExpr = "fixedKeyCheckMode(3)";
                    break;
                case TypeInt:
                    keyCheckModeExpr = "fixedKeyCheckMode(5)";
                    break;
                case TypeLong:
                    keyCheckModeExpr = "fixedKeyCheckMode(9)";
                    break;
                case TypeString:
                    keyCheckModeExpr = "KEY_CHECK_STRING";
                    break;
                case TypeBinary:
                    keyCheckModeExpr = "KEY_CHECK_BINARY";
                    break;
                case BeanKey bk:
                {
                    long fixedMax = 0;
                    var varTerms = new List<string>();
                    if (TryBuildBeanKeyUpperBound(bk, "_k_", ref fixedMax, varTerms))
                    {
                        if (varTerms.Count == 0)
                            keyCheckModeExpr = $"fixedKeyCheckMode({fixedMax})";
                        else
                            beanKeyCheckExpr = $"{fixedMax}L + {string.Join(" + ", varTerms)}";
                    }
                    break;
                }
            }
        }

        private static int WriteUIntSize(int v)
        {
            if (v < 0x80) return 1;
            if (v < 0x4000) return 2;
            if (v < 0x20_0000) return 3;
            if (v < 0x1000_0000) return 4;
            return 5;
        }

        // 前置字段可能因默认值省略，按最坏 delta = varId 计算 tag 上界。
        private static int MaxTagSize(int varId)
        {
            return varId < 0xf ? 1 : 1 + WriteUIntSize(varId - 0xf);
        }

        private static bool TryBuildBeanKeyUpperBound(BeanKey bk, string exprPrefix, ref long fixedMax, List<string> varTerms)
        {
            fixedMax += 1; // 末尾 WriteByte(0)
            foreach (var v in bk.VariablesIdOrder)
            {
                if (v.Transient)
                    continue;
                int tagMax = MaxTagSize(v.Id);
                switch (v.VariableType)
                {
                    case TypeBool:
                        fixedMax += tagMax + 1;
                        break;
                    case TypeByte:
                        fixedMax += tagMax + 2;
                        break;
                    case TypeShort:
                        fixedMax += tagMax + 3;
                        break;
                    case TypeInt:
                        fixedMax += tagMax + 5;
                        break;
                    case TypeLong:
                        fixedMax += tagMax + 9;
                        break;
                    case TypeFloat:
                        fixedMax += tagMax + 4;
                        break;
                    case TypeDouble:
                        fixedMax += tagMax + 8;
                        break;
                    case TypeVector2:
                        fixedMax += tagMax + 8;
                        break;
                    case TypeVector3:
                        fixedMax += tagMax + 12;
                        break;
                    case TypeVector4:
                    case TypeQuaternion:
                        fixedMax += tagMax + 16;
                        break;
                    case TypeVector2Int:
                        fixedMax += tagMax + 10;
                        break;
                    case TypeVector3Int:
                        fixedMax += tagMax + 15;
                        break;
                    case TypeString:
                        fixedMax += tagMax + 5;
                        varTerms.Add($"3L * {exprPrefix}.{v.Getter}.length()");
                        break;
                    case TypeBinary:
                        fixedMax += tagMax + 5;
                        varTerms.Add($"{exprPrefix}.{v.Getter}.size()");
                        break;
                    case BeanKey nested:
                        fixedMax += tagMax;
                        if (!TryBuildBeanKeyUpperBound(nested, $"{exprPrefix}.{v.Getter}", ref fixedMax, varTerms))
                            return false;
                        break;
                    default:
                        return false;
                }
            }
            return true;
        }
    }
}
