// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tRole extends TableX<Long, demo.Game.BRole>
        implements TableReadOnly<Long, demo.Game.BRole, demo.Game.BRoleReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BRole.class);

    public tRole() {
        super(-346746253, "demo_Game_tRole", null, fixedKeyCheckMode(9));
    }

    public tRole(String _s_) {
        super(-346746253, "demo_Game_tRole", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BRole> getValueClass() {
        return demo.Game.BRole.class;
    }

    public static final int VAR_Level = 1;
    public static final int VAR_Exp = 2;
    public static final int VAR_Money = 3;
    public static final int VAR_Hp = 4;
    public static final int VAR_DamageTotal = 5;
    public static final int VAR_Name = 6;
    public static final int VAR_Title = 7;
    public static final int VAR_Appearance = 8;
    public static final int VAR_GuildId = 9;
    public static final int VAR_CombatPower = 10;
    public static final int VAR_MapId = 11;
    public static final int VAR_PosX = 12;
    public static final int VAR_PosY = 13;
    public static final int VAR_Buffs = 14;
    public static final int VAR_Tags = 15;
    public static final int VAR_Stats = 16;
    public static final int VAR_LastLoginMs = 17;
    public static final int VAR_OnlineSeconds = 18;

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
    public demo.Game.BRole newValue() {
        return new demo.Game.BRole();
    }

    @Override
    public @Nullable BRoleReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}
