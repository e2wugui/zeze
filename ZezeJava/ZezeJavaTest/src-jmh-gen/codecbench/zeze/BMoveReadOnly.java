// auto-generated @formatter:off
package codecbench.zeze;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BMoveReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BMove copy();
    BMove.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getRoleId();
    int getX();
    int getY();
    int getZ();
    int getDirection();
    int getSpeed();
    long getTimestamp();
}
