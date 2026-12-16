// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

import Zeze.Serialize.ByteBuffer;
import Zeze.Transaction.TableX;
import Zeze.Transaction.TableReadOnly;
import org.jspecify.annotations.Nullable;

import Zeze.Builtin.Timer.BGameOnlineTimerReadOnly;
// 玩家在线时的定时器, 表名为"Zeze_Game_Online_tRoleTimers__{onlineSetName}", key是用户指定的timerId(用户指定的,或"@"+Base64编码的自动分配ID)
@SuppressWarnings({"ConstantConditions", "ConstantValue", "DuplicateBranchesInSwitch", "RedundantSuppression"})
public final class tRoleTimers extends TableX<String, Zeze.Builtin.Timer.BGameOnlineTimer>
        implements TableReadOnly<String, Zeze.Builtin.Timer.BGameOnlineTimer, Zeze.Builtin.Timer.BGameOnlineTimerReadOnly> {
    public tRoleTimers() {
        super(1198700620, "Zeze_Builtin_Game_Online_tRoleTimers");
    }

    public tRoleTimers(String _s_) {
        super(1198700620, "Zeze_Builtin_Game_Online_tRoleTimers", _s_);
    }

    @Override
    public Class<String> getKeyClass() {
        return String.class;
    }

    @Override
    public Class<Zeze.Builtin.Timer.BGameOnlineTimer> getValueClass() {
        return Zeze.Builtin.Timer.BGameOnlineTimer.class;
    }

    @Override
    public void registerLogs(Zeze.Transaction.LogRegistration _r_) {
        Zeze.Builtin.Timer.BGameOnlineTimer.registerLogs(_r_);
    }

    @Override
    public boolean isMemory() {
        return true;
    }

    public static final int VAR_RoleId = 1;
    public static final int VAR_TimerObj = 2;
    public static final int VAR_LoginVersion = 3;
    public static final int VAR_SerialId = 4;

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
    public Zeze.Builtin.Timer.BGameOnlineTimer newValue() {
        return new Zeze.Builtin.Timer.BGameOnlineTimer();
    }

    @Override
    public @Nullable BGameOnlineTimerReadOnly getReadOnly(String _k_) {
        return get(_k_);
    }
}
