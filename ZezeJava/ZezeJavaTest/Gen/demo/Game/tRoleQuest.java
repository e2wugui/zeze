// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tRoleQuest extends TableX<Long, demo.Game.BRoleQuest>
        implements TableReadOnly<Long, demo.Game.BRoleQuest, demo.Game.BRoleQuestReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("long", BRoleQuest.class);

    public tRoleQuest() {
        super(-1339072396, "demo_Game_tRoleQuest", null, fixedKeyCheckMode(9));
    }

    public tRoleQuest(String _s_) {
        super(-1339072396, "demo_Game_tRoleQuest", _s_, fixedKeyCheckMode(9));
    }

    @Override
    public Class<Long> getKeyClass() {
        return Long.class;
    }

    @Override
    public Class<demo.Game.BRoleQuest> getValueClass() {
        return demo.Game.BRoleQuest.class;
    }

    public static final int VAR_ActiveQuests = 1;
    public static final int VAR_CompletedQuests = 2;
    public static final int VAR_Tracks = 3;
    public static final int VAR_AuditLog = 4;
    public static final int VAR_DailyScore = 5;
    public static final int VAR_WorldBossContrib = 6;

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
    public demo.Game.BRoleQuest newValue() {
        return new demo.Game.BRoleQuest();
    }

    @Override
    public @Nullable BRoleQuestReadOnly getReadOnly(Long _k_) {
        return get(_k_);
    }
}
