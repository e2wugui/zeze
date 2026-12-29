// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tGuild extends TableX<Long, demo.Game.BGuild>
        implements TableReadOnly<Long, demo.Game.BGuild, demo.Game.BGuildReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BGuild.class);

    public tGuild() {
        super(-1911552614, "demo_Game_tGuild", null, fixedKeyCheckMode(9));
    }

    public tGuild(String _s_) {
        super(-1911552614, "demo_Game_tGuild", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BGuild> getValueClass() {
        return demo.Game.BGuild.class;
    }

    public static final int VAR_GuildId = 1;
    public static final int VAR_Name = 2;
    public static final int VAR_Level = 3;
    public static final int VAR_Fund = 4;
    public static final int VAR_Notice = 5;
    public static final int VAR_Members = 6;
    public static final int VAR_Warehouse = 7;
    public static final int VAR_RecentLogs = 8;
    public static final int VAR_SignInCount = 9;
    public static final int VAR_MemberSet = 10;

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
    public demo.Game.BGuild newValue() {
        return new demo.Game.BGuild();
    }

    @Override
    public @Nullable BGuildReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}
