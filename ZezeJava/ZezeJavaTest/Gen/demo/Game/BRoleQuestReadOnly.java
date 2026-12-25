// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BRoleQuestReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BRoleQuest copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BQuestState, demo.Game.BQuestStateReadOnly> getActiveQuestsReadOnly();
    Zeze.Transaction.Collections.PSet1ReadOnly<Integer> getCompletedQuestsReadOnly();
    Zeze.Transaction.Collections.PList1ReadOnly<Long> getTracksReadOnly();
    Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BLogEntry, demo.Game.BLogEntryReadOnly> getAuditLogReadOnly();
    int getDailyScore();
    long getWorldBossContrib();
}
