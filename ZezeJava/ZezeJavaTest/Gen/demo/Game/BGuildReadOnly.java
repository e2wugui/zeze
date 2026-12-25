// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BGuildReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BGuild copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getGuildId();
    String getName();
    int getLevel();
    long getFund();
    String getNotice();
    Zeze.Transaction.Collections.PMap2ReadOnly<Long, demo.Game.BGuildMember, demo.Game.BGuildMemberReadOnly> getMembersReadOnly();
    Zeze.Transaction.Collections.PMap2ReadOnly<Integer, demo.Game.BItem, demo.Game.BItemReadOnly> getWarehouseReadOnly();
    Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BLogEntry, demo.Game.BLogEntryReadOnly> getRecentLogsReadOnly();
    long getSignInCount();
    Zeze.Transaction.Collections.PSet1ReadOnly<Long> getMemberSetReadOnly();
}
