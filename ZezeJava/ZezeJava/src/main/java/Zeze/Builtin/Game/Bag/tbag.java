// auto-generated @formatter:off
package Zeze.Builtin.Game.Bag;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tbag extends TableX<Zeze.Builtin.Game.Bag.BBagKey, Zeze.Builtin.Game.Bag.BBag>
        implements TableReadOnly<Zeze.Builtin.Game.Bag.BBagKey, Zeze.Builtin.Game.Bag.BBag, Zeze.Builtin.Game.Bag.BBagReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BBagKey.class, BBag.class);

    public tbag() {
        super(863603985, "Zeze_Builtin_Game_Bag_tbag");
    }

    public tbag(String _s_) {
        super(863603985, "Zeze_Builtin_Game_Bag_tbag", _s_);
    }

    @Override
    public Class<Zeze.Builtin.Game.Bag.BBagKey> getKeyClass() {
        return Zeze.Builtin.Game.Bag.BBagKey.class;
    }

    @Override
    public Class<Zeze.Builtin.Game.Bag.BBag> getValueClass() {
        return Zeze.Builtin.Game.Bag.BBag.class;
    }

    public static final int VAR_Capacity = 1;
    public static final int VAR_Items = 2;

    @Override
    public Zeze.Builtin.Game.Bag.BBagKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.Game.Bag.BBagKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.Game.Bag.BBagKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.Game.Bag.BBagKey _k_) {
        if (17L + 3L * _k_.getBagName().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.Game.Bag.BBagKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.Game.Bag.BBagKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.Game.Bag.BBagKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.Game.Bag.BBagKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.Game.Bag.BBag newValue() {
        return new Zeze.Builtin.Game.Bag.BBag();
    }

    @Override
    public @Nullable BBagReadOnly getReadOnly(Zeze.Builtin.Game.Bag.BBagKey _k_) {
        return get(_k_);
    }
}
