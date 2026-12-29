// auto-generated @formatter:off
package Zeze.Builtin.Collections.BoolList;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tBoolList extends TableX<Zeze.Builtin.Collections.BoolList.BKey, Zeze.Builtin.Collections.BoolList.BValue>
        implements TableReadOnly<Zeze.Builtin.Collections.BoolList.BKey, Zeze.Builtin.Collections.BoolList.BValue, Zeze.Builtin.Collections.BoolList.BValueReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BKey.class, BValue.class);

    public tBoolList() {
        super(1535934961, "Zeze_Builtin_Collections_BoolList_tBoolList");
    }

    public tBoolList(String _s_) {
        super(1535934961, "Zeze_Builtin_Collections_BoolList_tBoolList", _s_);
    }

    @Override
    public Class<Zeze.Builtin.Collections.BoolList.BKey> getKeyClass() {
        return Zeze.Builtin.Collections.BoolList.BKey.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.BoolList.BValue> getValueClass() {
        return Zeze.Builtin.Collections.BoolList.BValue.class;
    }

    public static final int VAR_Item0 = 1;
    public static final int VAR_Item1 = 2;
    public static final int VAR_Item2 = 3;
    public static final int VAR_Item3 = 4;
    public static final int VAR_Item4 = 5;
    public static final int VAR_Item5 = 6;
    public static final int VAR_Item6 = 7;
    public static final int VAR_Item7 = 8;

    @Override
    public Zeze.Builtin.Collections.BoolList.BKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.Collections.BoolList.BKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.Collections.BoolList.BKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.Collections.BoolList.BKey _k_) {
        if (13L + 3L * _k_.getName().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.Collections.BoolList.BKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.Collections.BoolList.BKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.Collections.BoolList.BKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.Collections.BoolList.BKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.Collections.BoolList.BValue newValue() {
        return new Zeze.Builtin.Collections.BoolList.BValue();
    }

    @Override
    public @Nullable BValueReadOnly getReadOnly(Zeze.Builtin.Collections.BoolList.BKey _k_) {
        return get(_k_);
    }
}
