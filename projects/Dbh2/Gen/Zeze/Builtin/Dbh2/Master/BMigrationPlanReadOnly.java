// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

// 桶迁移协议：Master 为唯一拓扑提交点，每桶至多一个在途迁移
public interface BMigrationPlanReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BMigrationPlan copy();
    BMigrationPlan.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getMigrationId();
    long getSourceBucketId();
    long getSourceEpoch();
    boolean isIsMove();
    Zeze.Net.Binary getSplitKey();
    Zeze.Builtin.Dbh2.BBucketMetaReadOnly getTargetBucketReadOnly();
    long getNewSourceEpoch();
}
