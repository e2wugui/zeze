// auto-generated @formatter:off
package Zeze.Builtin.HttpSession;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

// key is http sessionid from cookie
@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tSession extends TableX<String, Zeze.Builtin.HttpSession.BSessionValue>
        implements TableReadOnly<String, Zeze.Builtin.HttpSession.BSessionValue, Zeze.Builtin.HttpSession.BSessionValueReadOnly> {
    public tSession() {
        super(223888315, "Zeze_Builtin_HttpSession_tSession");
    }

    public tSession(String _s_) {
        super(223888315, "Zeze_Builtin_HttpSession_tSession", _s_);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.HttpSession.BSessionValue> getValueClass() {
        return Zeze.Builtin.HttpSession.BSessionValue.class;
    }

    @Override
    public void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        Zeze.Builtin.HttpSession.BSessionValue.registerLogs(_r_);
    }

    public static final int VAR_CreateTime = 1;
    public static final int VAR_ExpireTime = 2;
    public static final int VAR_Properties = 3;

    @Override
    public String decodeKey(ByteBuffer _os_) {
        String _v_;
        _v_ = _os_.ReadString();
        return _v_;
    }

    @Override
    public ByteBuffer encodeKey(String _v_) {
        ByteBuffer _os_ = ByteBuffer.Allocate(16);
        _os_.WriteString(_v_);
        return _os_;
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
    public Zeze.Builtin.HttpSession.BSessionValue newValue() {
        return new Zeze.Builtin.HttpSession.BSessionValue();
    }

    @Override
    public @Nullable BSessionValueReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
