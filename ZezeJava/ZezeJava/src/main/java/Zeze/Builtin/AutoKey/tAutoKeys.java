// auto-generated @formatter:off
package Zeze.Builtin.AutoKey;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tAutoKeys extends TableX<Zeze.Builtin.AutoKey.BSeedKey, Zeze.Builtin.AutoKey.BAutoKey>
        implements TableReadOnly<Zeze.Builtin.AutoKey.BSeedKey, Zeze.Builtin.AutoKey.BAutoKey, Zeze.Builtin.AutoKey.BAutoKeyReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BSeedKey.class, BAutoKey.class);

    public tAutoKeys() {
        super(-716529252, "Zeze_Builtin_AutoKey_tAutoKeys");
    }

    public tAutoKeys(String _s_) {
        super(-716529252, "Zeze_Builtin_AutoKey_tAutoKeys", _s_);
    }

    @Override
    public Class<Zeze.Builtin.AutoKey.BSeedKey> getKeyClass() {
        return Zeze.Builtin.AutoKey.BSeedKey.class;
    }

    @Override
    public Class<Zeze.Builtin.AutoKey.BAutoKey> getValueClass() {
        return Zeze.Builtin.AutoKey.BAutoKey.class;
    }

    public static final int VAR_NextId = 1;

    @Override
    public Zeze.Builtin.AutoKey.BSeedKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.AutoKey.BSeedKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.AutoKey.BSeedKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.AutoKey.BSeedKey _k_) {
        if (13L + 3L * _k_.getKeyName().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.AutoKey.BSeedKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.AutoKey.BSeedKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.AutoKey.BSeedKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.AutoKey.BSeedKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.AutoKey.BAutoKey newValue() {
        return new Zeze.Builtin.AutoKey.BAutoKey();
    }

    @Override
    public @Nullable BAutoKeyReadOnly getReadOnly(Zeze.Builtin.AutoKey.BSeedKey _k_) {
        return get(_k_);
    }
}
