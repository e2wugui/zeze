// auto-generated @formatter:off
package Zeze.Builtin.Online;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BLocalsReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BLocals copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    Zeze.Transaction.Collections.PMap2ReadOnly<String, Zeze.Builtin.Online.BLocal, Zeze.Builtin.Online.BLocalReadOnly> getLoginsReadOnly();
    Zeze.Transaction.Collections.PMap1ReadOnly<String, Long> getLogoutDeadlinesReadOnly();
}
