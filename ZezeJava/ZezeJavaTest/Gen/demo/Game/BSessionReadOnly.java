// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BSessionReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BSession copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getLastActive();
    int getRoomId();
    int getConnId();
    long getLoginTimeMs();
    int getNodeId();
}
