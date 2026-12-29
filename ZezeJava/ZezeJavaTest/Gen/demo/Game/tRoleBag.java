// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tRoleBag extends TableX<Long, demo.Game.BRoleBag>
        implements TableReadOnly<Long, demo.Game.BRoleBag, demo.Game.BRoleBagReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BRoleBag.class);

    public tRoleBag() {
        super(-2078342960, "demo_Game_tRoleBag", null, fixedKeyCheckMode(9));
    }

    public tRoleBag(String _s_) {
        super(-2078342960, "demo_Game_tRoleBag", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BRoleBag> getValueClass() {
        return demo.Game.BRoleBag.class;
    }

    public static final int VAR_Capacity = 1;
    public static final int VAR_Bag = 2;
    public static final int VAR_Equip = 3;
    public static final int VAR_Warehouse = 4;
    public static final int VAR_LockedSlots = 5;
    public static final int VAR_SortVersion = 6;

    @Override
    public Long decodeKey(ByteBuffer _os_) {
        long _v_;
        _v_ = _os_.ReadLong();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(Long _v_) {
        return ByteBuffer.encodeLong(_v_);
    }

    @Override
    public Long decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        long _v_;
        _v_ = _s_.getLong("__key");
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Long _v_) {
        _s_.appendLong("__key", _v_);
    }

    @Override
    public demo.Game.BRoleBag newValue() {
        return new demo.Game.BRoleBag();
    }

    @Override
    public @Nullable BRoleBagReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}
