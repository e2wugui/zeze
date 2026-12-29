// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BTransactionStateReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BTransactionState copy();
    BTransactionState.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    int getState();
    Zeze.Transaction.Collections.PList1ReadOnly<String> getBucketsReadOnly();
    Zeze.Transaction.Collections.PList1ReadOnly<String> getFenceBucketsReadOnly();
    String getMaster();
    Zeze.Transaction.Collections.PList2ReadOnly<Zeze.Builtin.Dbh2.Commit.BCommitBucket, Zeze.Builtin.Dbh2.Commit.BCommitBucketReadOnly> getBucketIdentitiesReadOnly();
}
