// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BRoleReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BRole copy();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    int getLevel();
    long getExp();
    long getMoney();
    int getHp();
    long getDamageTotal();
    String getName();
    String getTitle();
    String getAppearance();
    long getGuildId();
    long getCombatPower();
    int getMapId();
    int getPosX();
    int getPosY();
    Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Long> getBuffsReadOnly();
    Zeze.Transaction.Collections.PSet1ReadOnly<String> getTagsReadOnly();
    Zeze.Transaction.Collections.PMap1ReadOnly<Integer, Integer> getStatsReadOnly();
    long getLastLoginMs();
    long getOnlineSeconds();
}
