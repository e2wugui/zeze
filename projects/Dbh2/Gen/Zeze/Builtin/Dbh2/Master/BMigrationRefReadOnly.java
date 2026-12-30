// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BMigrationRefReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BMigrationRef copy();
    BMigrationRef.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    String getDatabaseName();
    String getTableName();
    long getSourceBucketId();
    long getMigrationId();
    long getSourceEpoch();
    long getImportFenceToken();
    long getProgressSeq();
}
