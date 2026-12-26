// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import org.jspecify.annotations.Nullable;
import Zeze.Transaction.TableKey;

public interface BBatchReadOnly {
    long typeId();
    int preAllocSize();
    void encode(Zeze.Serialize.ByteBuffer _o_);
    void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_);
    boolean negativeCheck();
    BBatch copy();
    BBatch.Data toData();
    void buildString(StringBuilder _s_, int _l_);
    long objectId();
    int variableId();
    @Nullable TableKey tableKey();
    boolean isManaged();
    java.util.ArrayList<Zeze.Transaction.VariableMeta> variables();

    Zeze.Transaction.Collections.PMap1ReadOnly<Zeze.Net.Binary, Zeze.Net.Binary> getPutsReadOnly();
    Zeze.Transaction.Collections.PSet1ReadOnly<Zeze.Net.Binary> getDeletesReadOnly();
    String getQueryIp();
    int getQueryPort();
    long getTid();
    Zeze.Transaction.Collections.PMap1ReadOnly<Zeze.Net.Binary, Integer> getFenceGuardsReadOnly();
    boolean isFenced();
}
