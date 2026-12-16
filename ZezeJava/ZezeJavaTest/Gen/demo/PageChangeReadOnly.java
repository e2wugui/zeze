// auto-generated @formatter:off
package demo;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

// 只有 cursor 会产生独立的 BeanKey 日志。
public interface PageChangeReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    PageChange copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    demo.PageKey getCursor();
    Zeze.Transaction.Collections.PMap1ReadOnly<demo.PagePosition, demo.PagePosition> getPositionsReadOnly();
    Zeze.Transaction.Collections.PList1ReadOnly<demo.PagePosition> getHistoryReadOnly();
    Zeze.Transaction.Collections.PMap2ReadOnly<demo.PagePosition, Zeze.Transaction.GTable.BeanMap1<demo.PagePosition, demo.PagePosition>, Zeze.Transaction.GTable.BeanMap1ReadOnly<demo.PagePosition, demo.PagePosition>> getCellsReadOnly();
}
