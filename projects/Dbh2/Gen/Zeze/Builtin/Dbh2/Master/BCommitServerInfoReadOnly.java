// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

// CommitServer 注册与客户端自动发现协议（方案 B：Master 维护活跃协调器视图并实时推送）
public interface BCommitServerInfoReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BCommitServerInfo copy();
    BCommitServerInfo.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    String getHost();
    int getPort();
    boolean isDraining();
}
