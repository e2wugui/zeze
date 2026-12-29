// auto-generated @formatter:off
package Zeze.Builtin.RedoQueue;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tQueueLastTaskId extends TableX<String, Zeze.Builtin.RedoQueue.BTaskId>
        implements TableReadOnly<String, Zeze.Builtin.RedoQueue.BTaskId, Zeze.Builtin.RedoQueue.BTaskIdReadOnly> {
    public static final Zeze.Metadata.Schema.TableDef SCHEMA = Zeze.Metadata.Schema.table("string", BTaskId.class);

    public tQueueLastTaskId() {
        super(-1495051256, "Zeze_Builtin_RedoQueue_tQueueLastTaskId", null, KEY_CHECK_STRING);
    }

    public tQueueLastTaskId(String _s_) {
        super(-1495051256, "Zeze_Builtin_RedoQueue_tQueueLastTaskId", _s_, KEY_CHECK_STRING);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.RedoQueue.BTaskId> getValueClass() {
        return Zeze.Builtin.RedoQueue.BTaskId.class;
    }

    public static final int VAR_TaskId = 1;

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
    public Zeze.Builtin.RedoQueue.BTaskId newValue() {
        return new Zeze.Builtin.RedoQueue.BTaskId();
    }

    @Override
    public @Nullable BTaskIdReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
