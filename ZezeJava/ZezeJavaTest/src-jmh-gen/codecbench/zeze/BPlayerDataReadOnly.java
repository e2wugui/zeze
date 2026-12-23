// auto-generated @formatter:off
package codecbench.zeze;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BPlayerDataReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BPlayerData copy();
    BPlayerData.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    long getRoleId();
    String getName();
    Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BItem, codecbench.zeze.BItemReadOnly> getItemsReadOnly();
    Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BSkill, codecbench.zeze.BSkillReadOnly> getSkillsReadOnly();
    Zeze.Transaction.Collections.PList2ReadOnly<codecbench.zeze.BEquipment, codecbench.zeze.BEquipmentReadOnly> getEquipsReadOnly();
}
