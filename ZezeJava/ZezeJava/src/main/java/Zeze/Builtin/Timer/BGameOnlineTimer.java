// auto-generated @formatter:off
package Zeze.Builtin.Timer;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 用于Zeze.Game.Online.tRoleTimers内存表的value, 只处理玩家在线时的定时器
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BGameOnlineTimer extends Zeze.Transaction.Bean implements BGameOnlineTimerReadOnly {
    public static final long TYPEID = -3455653027701280193L;

    private long _RoleId; // 所属的角色ID
    private final Zeze.Builtin.Timer.BGameOnlineTimer.DynamicBean_TimerObj _TimerObj;

    public static final long DynamicTypeId_TimerObj_Zeze_Builtin_Timer_BCronTimer = -6995089347718168392L;

    public static final long DynamicTypeId_TimerObj_Zeze_Builtin_Timer_BSimpleTimer = 1832177636612857692L;

    public static final class DynamicBean_TimerObj extends Zeze.Transaction.DynamicBean.Typed<DynamicBean_TimerObj> {
        public DynamicBean_TimerObj() {
            super(2);
        }

        private DynamicBean_TimerObj(Zeze.Transaction.Bean value, long typeId) {
            super(2, value, typeId);
        }

        @Override
        protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value, long typeId) {
            return new DynamicBean_TimerObj(value, typeId);
        }

        @Override
        public long toTypeId(Zeze.Transaction.Bean _b_) {
            var _t_ = _b_.typeId();
            if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)
                return Zeze.Transaction.EmptyBean.TYPEID;
            if (_t_ == -6995089347718168392L)
                return -6995089347718168392L; // Zeze.Builtin.Timer.BCronTimer
            if (_t_ == 1832177636612857692L)
                return 1832177636612857692L; // Zeze.Builtin.Timer.BSimpleTimer
            throw new UnsupportedOperationException("Unknown Bean! dynamic@Zeze.Builtin.Timer.BGameOnlineTimer:TimerObj:" + _t_);
        }

        @Override
        public Zeze.Transaction.@Nullable Bean toBean(long _t_) {
            if (_t_ == -6995089347718168392L)
                return new Zeze.Builtin.Timer.BCronTimer();
            if (_t_ == 1832177636612857692L)
                return new Zeze.Builtin.Timer.BSimpleTimer();
            if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)
                return new Zeze.Transaction.EmptyBean();
            return null;
        }

        @Override
        protected Zeze.Transaction.DynamicBean createEmpty() {
            return new DynamicBean_TimerObj();
        }
    }

    private long _LoginVersion; // 创建时从tlocal.LoginVersion赋值, 用于触发时再与tonline.LoginVersion验证是否一致
    private long _SerialId; // 创建时从AutoKey("Zeze.Component.Timer.SerialId")分配, 用于触发后验证是否重置了该定时器

    private static final java.lang.invoke.VarHandle vh_RoleId;
    private static final java.lang.invoke.VarHandle vh_LoginVersion;
    private static final java.lang.invoke.VarHandle vh_SerialId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_RoleId = _l_.findVarHandle(BGameOnlineTimer.class, "_RoleId", long.class);
            vh_LoginVersion = _l_.findVarHandle(BGameOnlineTimer.class, "_LoginVersion", long.class);
            vh_SerialId = _l_.findVarHandle(BGameOnlineTimer.class, "_SerialId", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getRoleId() {
        if (!isManaged())
            return _RoleId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _RoleId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _RoleId;
    }

    public void setRoleId(long _v_) {
        if (!isManaged()) {
            _RoleId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_RoleId, _v_));
    }

    public Zeze.Builtin.Timer.BGameOnlineTimer.DynamicBean_TimerObj getTimerObj() {
        return _TimerObj;
    }

    public Zeze.Builtin.Timer.BCronTimer getTimerObj_Zeze_Builtin_Timer_BCronTimer() {
        return (Zeze.Builtin.Timer.BCronTimer)_TimerObj.getBean();
    }

    public void setTimerObj(Zeze.Builtin.Timer.BCronTimer _v_) {
        _TimerObj.setBean(_v_);
    }

    public Zeze.Builtin.Timer.BSimpleTimer getTimerObj_Zeze_Builtin_Timer_BSimpleTimer() {
        return (Zeze.Builtin.Timer.BSimpleTimer)_TimerObj.getBean();
    }

    public void setTimerObj(Zeze.Builtin.Timer.BSimpleTimer _v_) {
        _TimerObj.setBean(_v_);
    }

    @Override
    public Zeze.Transaction.DynamicBeanReadOnly getTimerObjReadOnly() {
        return _TimerObj;
    }

    @Override
    public Zeze.Builtin.Timer.BCronTimerReadOnly getTimerObj_Zeze_Builtin_Timer_BCronTimerReadOnly() {
        return (Zeze.Builtin.Timer.BCronTimer)_TimerObj.getBean();
    }

    @Override
    public Zeze.Builtin.Timer.BSimpleTimerReadOnly getTimerObj_Zeze_Builtin_Timer_BSimpleTimerReadOnly() {
        return (Zeze.Builtin.Timer.BSimpleTimer)_TimerObj.getBean();
    }

    @Override
    public long getLoginVersion() {
        if (!isManaged())
            return _LoginVersion;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LoginVersion;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _LoginVersion;
    }

    public void setLoginVersion(long _v_) {
        if (!isManaged()) {
            _LoginVersion = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_LoginVersion, _v_));
    }

    @Override
    public long getSerialId() {
        if (!isManaged())
            return _SerialId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SerialId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _SerialId;
    }

    public void setSerialId(long _v_) {
        if (!isManaged()) {
            _SerialId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_SerialId, _v_));
    }

    @SuppressWarnings("deprecation")
    public BGameOnlineTimer() {
        _TimerObj = new DynamicBean_TimerObj();
    }

    @SuppressWarnings("deprecation")
    public BGameOnlineTimer(long _RoleId_, long _LoginVersion_, long _SerialId_) {
        _RoleId = _RoleId_;
        _TimerObj = new DynamicBean_TimerObj();
        _LoginVersion = _LoginVersion_;
        _SerialId = _SerialId_;
    }

    @Override
    public void reset() {
        setRoleId(0);
        _TimerObj.reset();
        setLoginVersion(0);
        setSerialId(0);
        _unknown_ = null;
    }

    public void assign(BGameOnlineTimer _o_) {
        setRoleId(_o_.getRoleId());
        _TimerObj.assign(_o_._TimerObj);
        setLoginVersion(_o_.getLoginVersion());
        setSerialId(_o_.getSerialId());
        _unknown_ = _o_._unknown_;
    }

    @SuppressWarnings("deprecation")
    private BGameOnlineTimer(BGameOnlineTimer _o_) {
        setRoleId(_o_.getRoleId());
        _TimerObj = _o_._TimerObj.copyForField();
        setLoginVersion(_o_.getLoginVersion());
        setSerialId(_o_.getSerialId());
        _unknown_ = _o_._unknown_;
    }

    public BGameOnlineTimer copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BGameOnlineTimer copy() {
        return new BGameOnlineTimer(this);
    }

    public static void swap(BGameOnlineTimer _a_, BGameOnlineTimer _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public String toString() {
        var _s_ = new StringBuilder();
        buildString(_s_, 0);
        return _s_.toString();
    }

    @Override
    public void buildString(StringBuilder _s_, int _l_) {
        var _i1_ = Zeze.Util.Str.indent(_l_ + 4);
        _s_.append("Zeze.Builtin.Timer.BGameOnlineTimer: {\n");
        _s_.append(_i1_).append("RoleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("TimerObj=");
        _TimerObj.getBean().buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("LoginVersion=").append(getLoginVersion()).append(",\n");
        _s_.append(_i1_).append("SerialId=").append(getSerialId()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static int _PRE_ALLOC_SIZE_ = 16;

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_;
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_ = _s_;
    }

    private byte @Nullable [] _unknown_;

    public byte @Nullable [] unknown() {
        return _unknown_;
    }

    public void clearUnknown() {
        _unknown_ = null;
    }

    @Override
    public void encode(ByteBuffer _o_) {
        ByteBuffer _u_ = null;
        var _ua_ = _unknown_;
        var _ui_ = _ua_ != null ? (_u_ = ByteBuffer.Wrap(_ua_)).readUnknownIndex() : Long.MAX_VALUE;
        int _i_ = 0;
        {
            long _x_ = getRoleId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = _TimerObj;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.DYNAMIC);
                _x_.encode(_o_);
            }
        }
        {
            long _x_ = getLoginVersion();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSerialId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.writeAllUnknownFields(_i_, _ui_, _u_);
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        ByteBuffer _u_ = null;
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            setRoleId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRoleId(0);
        if (_i_ == 2) {
            _o_.ReadDynamic(_TimerObj, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _TimerObj.reset();
        if (_i_ == 3) {
            setLoginVersion(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLoginVersion(0);
        if (_i_ == 4) {
            setSerialId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSerialId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGameOnlineTimer))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGameOnlineTimer)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (!_TimerObj.equals(_b_._TimerObj))
            return false;
        if (getLoginVersion() != _b_.getLoginVersion())
            return false;
        if (getSerialId() != _b_.getSerialId())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _TimerObj.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _TimerObj.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        if (_TimerObj.negativeCheck())
            return true;
        if (getLoginVersion() < 0)
            return true;
        if (getSerialId() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _RoleId = _o_.ReadLong(_t_); return true;
        case 2: _TimerObj.applyDelta(_t_, _o_); return true;
        case 3: _LoginVersion = _o_.ReadLong(_t_); return true;
        case 4: _SerialId = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "RoleId"));
        Zeze.Serialize.Helper.decodeJsonDynamic(_TimerObj, _r_.getString(_pn_ + "TimerObj"));
        setLoginVersion(_r_.getLong(_pn_ + "LoginVersion"));
        setSerialId(_r_.getLong(_pn_ + "SerialId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendLong(_pn_ + "RoleId", getRoleId());
        _s_.appendString(_pn_ + "TimerObj", Zeze.Serialize.Helper.encodeJson(_TimerObj));
        _s_.appendLong(_pn_ + "LoginVersion", getLoginVersion());
        _s_.appendLong(_pn_ + "SerialId", getSerialId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "RoleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TimerObj", "dynamic", "", "Zeze.Builtin.Timer.BCronTimer,Zeze.Builtin.Timer.BSimpleTimer"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "LoginVersion", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "SerialId", "long", "", ""));
        return _v_;
    }
}
