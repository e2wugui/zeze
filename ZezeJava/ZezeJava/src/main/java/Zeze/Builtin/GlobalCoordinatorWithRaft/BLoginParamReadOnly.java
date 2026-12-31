// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BLoginParamReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BLoginParam copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    int getServerId();
    int getGlobalCoordinatorHashIndex();
    boolean isDebugMode();
    long getInstanceId();
    long getExitedInstanceId();
    long getPermissionEpoch();
    int getShardCount();
}
