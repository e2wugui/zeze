// auto-generated @formatter:off
package Zeze.Builtin.Collections.Queue;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

// key: Queue的Name
@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tQueues extends TableX<String, Zeze.Builtin.Collections.Queue.BQueue>
        implements TableReadOnly<String, Zeze.Builtin.Collections.Queue.BQueue, Zeze.Builtin.Collections.Queue.BQueueReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("string", BQueue.class);

    public tQueues() {
        super(1005923355, "Zeze_Builtin_Collections_Queue_tQueues", null, KEY_CHECK_STRING);
    }

    public tQueues(String _s_) {
        super(1005923355, "Zeze_Builtin_Collections_Queue_tQueues", _s_, KEY_CHECK_STRING);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.Collections.Queue.BQueue> getValueClass() {
        return Zeze.Builtin.Collections.Queue.BQueue.class;
    }

    public static final int VAR_HeadNodeId = 1;
    public static final int VAR_TailNodeId = 2;
    public static final int VAR_Count = 3;
    public static final int VAR_LastNodeId = 4;
    public static final int VAR_LoadSerialNo = 5;
    public static final int VAR_HeadNodeKey = 6;
    public static final int VAR_TailNodeKey = 7;

    @Override
    public String decodeKey(ByteBuffer _os_) {
        String _v_;
        _v_ = _os_.ReadString();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(String _v_) {
        return ByteBuffer.encodeString(_v_);
    }

    @Override
    public String decodeKeyResultSet(java.sql.ResultSet _s_) throws java.sql.SQLException {
        String _v_;
        _v_ = _s_.getString("__key");
        if (_v_ == null)
            _v_ = "";
        return _v_;
    }

    @Override
    public void encodeKeySQLStatement(Zeze.Serialize.SQLStatement _s_, String _v_) {
        _s_.appendString("__key", _v_);
    }

    @Override
    public Zeze.Builtin.Collections.Queue.BQueue newValue() {
        return new Zeze.Builtin.Collections.Queue.BQueue();
    }

    @Override
    public @Nullable BQueueReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
