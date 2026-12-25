// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BItemExtraEquipReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BItemExtraEquip copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    int getEnhanceLevel();
    int getDurability();
    int getSocketCount();
    String getBindTag();
    Zeze.Transaction.Collections.PList2ReadOnly<demo.Game.BAffix, demo.Game.BAffixReadOnly> getAffixesReadOnly();
    Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Integer> getGemsReadOnly();
}
