// auto-generated @formatter:off
package Zeze.Builtin.Online;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tonline extends TableX<String, Zeze.Builtin.Online.BOnlines>
        implements TableReadOnly<String, Zeze.Builtin.Online.BOnlines, Zeze.Builtin.Online.BOnlinesReadOnly> {
    public tonline() {
        super(-2094601796, "Zeze_Builtin_Online_tonline");
    }

    public tonline(String _s_) {
        super(-2094601796, "Zeze_Builtin_Online_tonline", _s_);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.Online.BOnlines> getValueClass() {
        return Zeze.Builtin.Online.BOnlines.class;
    }

    @Override
    public void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        Zeze.Builtin.Online.BOnlines.registerLogs(_r_);
    }

    public static final int VAR_Logins = 1;
    public static final int VAR_LastLoginVersion = 2;
    public static final int VAR_Account = 3;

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
    public Zeze.Builtin.Online.BOnlines newValue() {
        return new Zeze.Builtin.Online.BOnlines();
    }

    @Override
    public @Nullable BOnlinesReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
