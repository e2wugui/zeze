// auto-generated @formatter:off
package codecbench.zeze;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BItemReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BItem copy();
    BItem.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getId();
    int getTemplateId();
    int getCount();
    Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BAttribute, codecbench.zeze.BAttributeReadOnly> getAttributesReadOnly();
}
