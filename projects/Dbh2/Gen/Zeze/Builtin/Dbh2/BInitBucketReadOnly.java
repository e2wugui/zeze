// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

// 桶初始化与迁移导入协议
public interface BInitBucketReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BInitBucket copy();
    BInitBucket.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    Zeze.Builtin.Dbh2.BBucketMetaReadOnly getMetaReadOnly();
    long getMigrationId();
}
