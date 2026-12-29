// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BGuildMember extends Zeze.Transaction.Collections.MapValueBean implements BGuildMemberReadOnly {
    public static final long TYPEID = 5104601207701088699L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BGuildMember.class, TYPEID, BGuildMember::new)
            .field(1, "RoleId", "long")
            .field(2, "Position", "int")
            .field(3, "Contribution", "long")
            .field(4, "LastSignDay", "int")
            .field(5, "JoinTimeMs", "long")
            .build();

    private long _RoleId;
    private int _Position;
    private long _Contribution;
    private int _LastSignDay;
    private long _JoinTimeMs;

    private static final java.lang.invoke.VarHandle vh_RoleId;
    private static final java.lang.invoke.VarHandle vh_Position;
    private static final java.lang.invoke.VarHandle vh_Contribution;
    private static final java.lang.invoke.VarHandle vh_LastSignDay;
    private static final java.lang.invoke.VarHandle vh_JoinTimeMs;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_RoleId = _l_.findVarHandle(BGuildMember.class, "_RoleId", long.class);
            vh_Position = _l_.findVarHandle(BGuildMember.class, "_Position", int.class);
            vh_Contribution = _l_.findVarHandle(BGuildMember.class, "_Contribution", long.class);
            vh_LastSignDay = _l_.findVarHandle(BGuildMember.class, "_LastSignDay", int.class);
            vh_JoinTimeMs = _l_.findVarHandle(BGuildMember.class, "_JoinTimeMs", long.class);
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

    @Override
    public int getPosition() {
        if (!isManaged())
            return _Position;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Position;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Position;
    }

    public void setPosition(int _v_) {
        if (!isManaged()) {
            _Position = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Position, _v_));
    }

    @Override
    public long getContribution() {
        if (!isManaged())
            return _Contribution;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Contribution;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Contribution;
    }

    public void setContribution(long _v_) {
        if (!isManaged()) {
            _Contribution = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_Contribution, _v_));
    }

    @Override
    public int getLastSignDay() {
        if (!isManaged())
            return _LastSignDay;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LastSignDay;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _LastSignDay;
    }

    public void setLastSignDay(int _v_) {
        if (!isManaged()) {
            _LastSignDay = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_LastSignDay, _v_));
    }

    @Override
    public long getJoinTimeMs() {
        if (!isManaged())
            return _JoinTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _JoinTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _JoinTimeMs;
    }

    public void setJoinTimeMs(long _v_) {
        if (!isManaged()) {
            _JoinTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_JoinTimeMs, _v_));
    }

    public BGuildMember() {
    }

    public BGuildMember(long _RoleId_, int _Position_, long _Contribution_, int _LastSignDay_, long _JoinTimeMs_) {
        _RoleId = _RoleId_;
        _Position = _Position_;
        _Contribution = _Contribution_;
        _LastSignDay = _LastSignDay_;
        _JoinTimeMs = _JoinTimeMs_;
    }

    @Override
    public void reset() {
        setRoleId(0);
        setPosition(0);
        setContribution(0);
        setLastSignDay(0);
        setJoinTimeMs(0);
        _unknown_ = null;
    }

    public void assign(BGuildMember _o_) {
        if (_o_ == this)
            return;
        setRoleId(_o_.getRoleId());
        setPosition(_o_.getPosition());
        setContribution(_o_.getContribution());
        setLastSignDay(_o_.getLastSignDay());
        setJoinTimeMs(_o_.getJoinTimeMs());
        _unknown_ = _o_._unknown_;
    }

    public BGuildMember copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BGuildMember copy() {
        var _c_ = new BGuildMember();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BGuildMember _a_, BGuildMember _b_) {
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
        _s_.append("demo.Game.BGuildMember: {\n");
        _s_.append(_i1_).append("RoleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("Position=").append(getPosition()).append(",\n");
        _s_.append(_i1_).append("Contribution=").append(getContribution()).append(",\n");
        _s_.append(_i1_).append("LastSignDay=").append(getLastSignDay()).append(",\n");
        _s_.append(_i1_).append("JoinTimeMs=").append(getJoinTimeMs()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get();
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_);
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
            int _x_ = getPosition();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getContribution();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getLastSignDay();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getJoinTimeMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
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
            setPosition(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPosition(0);
        if (_i_ == 3) {
            setContribution(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setContribution(0);
        if (_i_ == 4) {
            setLastSignDay(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLastSignDay(0);
        if (_i_ == 5) {
            setJoinTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setJoinTimeMs(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGuildMember))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGuildMember)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (getPosition() != _b_.getPosition())
            return false;
        if (getContribution() != _b_.getContribution())
            return false;
        if (getLastSignDay() != _b_.getLastSignDay())
            return false;
        if (getJoinTimeMs() != _b_.getJoinTimeMs())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        if (getPosition() < 0)
            return true;
        if (getContribution() < 0)
            return true;
        if (getLastSignDay() < 0)
            return true;
        if (getJoinTimeMs() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _RoleId = _o_.ReadLong(_t_); return true;
        case 2: _Position = _o_.ReadInt(_t_); return true;
        case 3: _Contribution = _o_.ReadLong(_t_); return true;
        case 4: _LastSignDay = _o_.ReadInt(_t_); return true;
        case 5: _JoinTimeMs = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "RoleId"));
        setPosition(_r_.getInt(_pn_ + "Position"));
        setContribution(_r_.getLong(_pn_ + "Contribution"));
        setLastSignDay(_r_.getInt(_pn_ + "LastSignDay"));
        setJoinTimeMs(_r_.getLong(_pn_ + "JoinTimeMs"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "RoleId", getRoleId());
        _s_.appendInt(_pn_ + "Position", getPosition());
        _s_.appendLong(_pn_ + "Contribution", getContribution());
        _s_.appendInt(_pn_ + "LastSignDay", getLastSignDay());
        _s_.appendLong(_pn_ + "JoinTimeMs", getJoinTimeMs());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "RoleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Position", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Contribution", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "LastSignDay", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "JoinTimeMs", "long", "", ""));
        return _v_;
    }
}
