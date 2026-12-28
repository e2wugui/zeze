// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BBucketMetaReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BBucketMeta copy();
    BBucketMeta.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    String getDatabaseName();
    String getTableName();
    Zeze.Net.Binary getKeyFirst();
    Zeze.Net.Binary getKeyLast();
    String getRaftConfig();
    Zeze.Transaction.Collections.PMap1ReadOnly<String, String> getHost2RaftReadOnly();
    long getSourceTerm();
    String getSourceRaft();
}
