// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tRoleSocial extends TableX<Long, demo.Game.BRoleSocial>
        implements TableReadOnly<Long, demo.Game.BRoleSocial, demo.Game.BRoleSocialReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BRoleSocial.class);

    public tRoleSocial() {
        super(-495524786, "demo_Game_tRoleSocial", null, fixedKeyCheckMode(9));
    }

    public tRoleSocial(String _s_) {
        super(-495524786, "demo_Game_tRoleSocial", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BRoleSocial> getValueClass() {
        return demo.Game.BRoleSocial.class;
    }

    public static final int VAR_Friends = 1;
    public static final int VAR_Blocked = 2;
    public static final int VAR_RecentPartners = 3;
    public static final int VAR_MailCount = 4;
    public static final int VAR_Signature = 5;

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
    public demo.Game.BRoleSocial newValue() {
        return new demo.Game.BRoleSocial();
    }

    @Override
    public @Nullable BRoleSocialReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}
