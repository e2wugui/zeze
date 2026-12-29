// auto-generated @formatter:off
package Zeze.Builtin.Collections.Queue;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tQueueNodes extends TableX<Zeze.Builtin.Collections.Queue.BQueueNodeKey, Zeze.Builtin.Collections.Queue.BQueueNode>
        implements TableReadOnly<Zeze.Builtin.Collections.Queue.BQueueNodeKey, Zeze.Builtin.Collections.Queue.BQueueNode, Zeze.Builtin.Collections.Queue.BQueueNodeReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table(BQueueNodeKey.class, BQueueNode.class);

    public tQueueNodes() {
        super(-117984600, "Zeze_Builtin_Collections_Queue_tQueueNodes");
    }

    public tQueueNodes(String _s_) {
        super(-117984600, "Zeze_Builtin_Collections_Queue_tQueueNodes", _s_);
    }

    @Override
    public Class<Zeze.Builtin.Collections.Queue.BQueueNodeKey> getKeyClass() {
        return Zeze.Builtin.Collections.Queue.BQueueNodeKey.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.Queue.BQueueNode> getValueClass() {
        return Zeze.Builtin.Collections.Queue.BQueueNode.class;
    }

    public static final int VAR_NextNodeId = 1;
    public static final int VAR_Values = 2;
    public static final int VAR_NextNodeKey = 3;

    @Override
    public Zeze.Builtin.Collections.Queue.BQueueNodeKey decodeKey(ByteBuffer _os_) {
        return Zeze.Builtin.Collections.Queue.BQueueNodeKey.readFrom(_os_);
    }

    @Override
    public ByteBuffer encodeKey(Zeze.Builtin.Collections.Queue.BQueueNodeKey _v_) {
        return ByteBuffer.encode(_v_);
    }

    @Override
    protected void checkCustomKeyLength(String _t_, Zeze.Builtin.Collections.Queue.BQueueNodeKey _k_) {
        if (17L + 3L * _k_.getName().length() > Zeze.Transaction.Database.eMaxKeyLength)
            super.checkCustomKeyLength(_t_, _k_);
    }

    @Override
    public Zeze.Builtin.Collections.Queue.BQueueNodeKey decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        var _p_ = new java.util.ArrayList<String>();
        Zeze.Builtin.Collections.Queue.BQueueNodeKey _v_;
        _p_.add("__key");
        try {
            _v_ = Zeze.Builtin.Collections.Queue.BQueueNodeKey.readFromResultSet(_p_, _s_);
        } finally {
            _p_.removeLast();
        }
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, Zeze.Builtin.Collections.Queue.BQueueNodeKey _v_) {
        var _p_ = new java.util.ArrayList<String>();
        _p_.add("__key");
        _v_.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public Zeze.Builtin.Collections.Queue.BQueueNode newValue() {
        return new Zeze.Builtin.Collections.Queue.BQueueNode();
    }

    @Override
    public @Nullable BQueueNodeReadOnly getReadOnly(Zeze.Builtin.Collections.Queue.BQueueNodeKey _k_) {
        return get(_k_);
    }
}
