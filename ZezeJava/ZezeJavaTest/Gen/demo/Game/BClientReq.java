// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BClientReq extends Zeze.Transaction.Bean implements BClientReqReadOnly {
    public static final long TYPEID = 6960924239027098293L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BClientReq.class, TYPEID, BClientReq::new)
            .field(1, "RoleId", "long")
            .field(2, "OpCode", "int")
            .field(3, "WindowId", "int")
            .field(4, "Arg0", "long")
            .field(5, "Arg1", "long")
            .field(6, "Arg2", "long")
            .field(7, "Arg3", "int")
            .field(8, "Arg4", "int")
            .field(9, "ClientSendNanos", "long")
            .field(10, "Note", "string")
            .build();

    private long _RoleId;
    private int _OpCode;
    private int _WindowId;
    private long _Arg0;
    private long _Arg1;
    private long _Arg2;
    private int _Arg3;
    private int _Arg4;
    private long _ClientSendNanos;
    private String _Note;

    private static final java.lang.invoke.VarHandle vh_RoleId;
    private static final java.lang.invoke.VarHandle vh_OpCode;
    private static final java.lang.invoke.VarHandle vh_WindowId;
    private static final java.lang.invoke.VarHandle vh_Arg0;
    private static final java.lang.invoke.VarHandle vh_Arg1;
    private static final java.lang.invoke.VarHandle vh_Arg2;
    private static final java.lang.invoke.VarHandle vh_Arg3;
    private static final java.lang.invoke.VarHandle vh_Arg4;
    private static final java.lang.invoke.VarHandle vh_ClientSendNanos;
    private static final java.lang.invoke.VarHandle vh_Note;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_RoleId = _l_.findVarHandle(BClientReq.class, "_RoleId", long.class);
            vh_OpCode = _l_.findVarHandle(BClientReq.class, "_OpCode", int.class);
            vh_WindowId = _l_.findVarHandle(BClientReq.class, "_WindowId", int.class);
            vh_Arg0 = _l_.findVarHandle(BClientReq.class, "_Arg0", long.class);
            vh_Arg1 = _l_.findVarHandle(BClientReq.class, "_Arg1", long.class);
            vh_Arg2 = _l_.findVarHandle(BClientReq.class, "_Arg2", long.class);
            vh_Arg3 = _l_.findVarHandle(BClientReq.class, "_Arg3", int.class);
            vh_Arg4 = _l_.findVarHandle(BClientReq.class, "_Arg4", int.class);
            vh_ClientSendNanos = _l_.findVarHandle(BClientReq.class, "_ClientSendNanos", long.class);
            vh_Note = _l_.findVarHandle(BClientReq.class, "_Note", String.class);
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
    public int getOpCode() {
        if (!isManaged())
            return _OpCode;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _OpCode;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _OpCode;
    }

    public void setOpCode(int _v_) {
        if (!isManaged()) {
            _OpCode = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_OpCode, _v_));
    }

    @Override
    public int getWindowId() {
        if (!isManaged())
            return _WindowId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _WindowId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _WindowId;
    }

    public void setWindowId(int _v_) {
        if (!isManaged()) {
            _WindowId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_WindowId, _v_));
    }

    @Override
    public long getArg0() {
        if (!isManaged())
            return _Arg0;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Arg0;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Arg0;
    }

    public void setArg0(long _v_) {
        if (!isManaged()) {
            _Arg0 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_Arg0, _v_));
    }

    @Override
    public long getArg1() {
        if (!isManaged())
            return _Arg1;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Arg1;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _Arg1;
    }

    public void setArg1(long _v_) {
        if (!isManaged()) {
            _Arg1 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_Arg1, _v_));
    }

    @Override
    public long getArg2() {
        if (!isManaged())
            return _Arg2;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Arg2;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _Arg2;
    }

    public void setArg2(long _v_) {
        if (!isManaged()) {
            _Arg2 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 6, vh_Arg2, _v_));
    }

    @Override
    public int getArg3() {
        if (!isManaged())
            return _Arg3;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Arg3;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _Arg3;
    }

    public void setArg3(int _v_) {
        if (!isManaged()) {
            _Arg3 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 7, vh_Arg3, _v_));
    }

    @Override
    public int getArg4() {
        if (!isManaged())
            return _Arg4;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Arg4;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 8);
        return log != null ? log.value : _Arg4;
    }

    public void setArg4(int _v_) {
        if (!isManaged()) {
            _Arg4 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 8, vh_Arg4, _v_));
    }

    @Override
    public long getClientSendNanos() {
        if (!isManaged())
            return _ClientSendNanos;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ClientSendNanos;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 9);
        return log != null ? log.value : _ClientSendNanos;
    }

    public void setClientSendNanos(long _v_) {
        if (!isManaged()) {
            _ClientSendNanos = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 9, vh_ClientSendNanos, _v_));
    }

    @Override
    public String getNote() {
        if (!isManaged())
            return _Note;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Note;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 10);
        return log != null ? log.stringValue() : _Note;
    }

    public void setNote(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Note = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 10, vh_Note, _v_));
    }

    public BClientReq() {
        _Note = "";
    }

    public BClientReq(long _RoleId_, int _OpCode_, int _WindowId_, long _Arg0_, long _Arg1_, long _Arg2_, int _Arg3_, int _Arg4_, long _ClientSendNanos_, @Nullable String _Note_) {
        _RoleId = _RoleId_;
        _OpCode = _OpCode_;
        _WindowId = _WindowId_;
        _Arg0 = _Arg0_;
        _Arg1 = _Arg1_;
        _Arg2 = _Arg2_;
        _Arg3 = _Arg3_;
        _Arg4 = _Arg4_;
        _ClientSendNanos = _ClientSendNanos_;
        if (_Note_ == null)
            _Note_ = "";
        _Note = _Note_;
    }

    @Override
    public void reset() {
        setRoleId(0);
        setOpCode(0);
        setWindowId(0);
        setArg0(0);
        setArg1(0);
        setArg2(0);
        setArg3(0);
        setArg4(0);
        setClientSendNanos(0);
        setNote("");
        _unknown_ = null;
    }

    public void assign(BClientReq _o_) {
        if (_o_ == this)
            return;
        setRoleId(_o_.getRoleId());
        setOpCode(_o_.getOpCode());
        setWindowId(_o_.getWindowId());
        setArg0(_o_.getArg0());
        setArg1(_o_.getArg1());
        setArg2(_o_.getArg2());
        setArg3(_o_.getArg3());
        setArg4(_o_.getArg4());
        setClientSendNanos(_o_.getClientSendNanos());
        setNote(_o_.getNote());
        _unknown_ = _o_._unknown_;
    }

    public BClientReq copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BClientReq copy() {
        var _c_ = new BClientReq();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BClientReq _a_, BClientReq _b_) {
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
        _s_.append("demo.Game.BClientReq: {\n");
        _s_.append(_i1_).append("RoleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("OpCode=").append(getOpCode()).append(",\n");
        _s_.append(_i1_).append("WindowId=").append(getWindowId()).append(",\n");
        _s_.append(_i1_).append("Arg0=").append(getArg0()).append(",\n");
        _s_.append(_i1_).append("Arg1=").append(getArg1()).append(",\n");
        _s_.append(_i1_).append("Arg2=").append(getArg2()).append(",\n");
        _s_.append(_i1_).append("Arg3=").append(getArg3()).append(",\n");
        _s_.append(_i1_).append("Arg4=").append(getArg4()).append(",\n");
        _s_.append(_i1_).append("ClientSendNanos=").append(getClientSendNanos()).append(",\n");
        _s_.append(_i1_).append("Note=").append(getNote()).append('\n');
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
            int _x_ = getOpCode();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getWindowId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getArg0();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getArg1();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getArg2();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getArg3();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getArg4();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getClientSendNanos();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 9, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getNote();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 10, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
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
            setOpCode(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setOpCode(0);
        if (_i_ == 3) {
            setWindowId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setWindowId(0);
        if (_i_ == 4) {
            setArg0(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setArg0(0);
        if (_i_ == 5) {
            setArg1(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setArg1(0);
        if (_i_ == 6) {
            setArg2(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setArg2(0);
        if (_i_ == 7) {
            setArg3(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setArg3(0);
        if (_i_ == 8) {
            setArg4(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setArg4(0);
        if (_i_ == 9) {
            setClientSendNanos(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setClientSendNanos(0);
        if (_i_ == 10) {
            setNote(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setNote("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BClientReq))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BClientReq)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (getOpCode() != _b_.getOpCode())
            return false;
        if (getWindowId() != _b_.getWindowId())
            return false;
        if (getArg0() != _b_.getArg0())
            return false;
        if (getArg1() != _b_.getArg1())
            return false;
        if (getArg2() != _b_.getArg2())
            return false;
        if (getArg3() != _b_.getArg3())
            return false;
        if (getArg4() != _b_.getArg4())
            return false;
        if (getClientSendNanos() != _b_.getClientSendNanos())
            return false;
        if (!getNote().equals(_b_.getNote()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        if (getOpCode() < 0)
            return true;
        if (getWindowId() < 0)
            return true;
        if (getArg0() < 0)
            return true;
        if (getArg1() < 0)
            return true;
        if (getArg2() < 0)
            return true;
        if (getArg3() < 0)
            return true;
        if (getArg4() < 0)
            return true;
        if (getClientSendNanos() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _RoleId = _o_.ReadLong(_t_); return true;
        case 2: _OpCode = _o_.ReadInt(_t_); return true;
        case 3: _WindowId = _o_.ReadInt(_t_); return true;
        case 4: _Arg0 = _o_.ReadLong(_t_); return true;
        case 5: _Arg1 = _o_.ReadLong(_t_); return true;
        case 6: _Arg2 = _o_.ReadLong(_t_); return true;
        case 7: _Arg3 = _o_.ReadInt(_t_); return true;
        case 8: _Arg4 = _o_.ReadInt(_t_); return true;
        case 9: _ClientSendNanos = _o_.ReadLong(_t_); return true;
        case 10: _Note = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "RoleId"));
        setOpCode(_r_.getInt(_pn_ + "OpCode"));
        setWindowId(_r_.getInt(_pn_ + "WindowId"));
        setArg0(_r_.getLong(_pn_ + "Arg0"));
        setArg1(_r_.getLong(_pn_ + "Arg1"));
        setArg2(_r_.getLong(_pn_ + "Arg2"));
        setArg3(_r_.getInt(_pn_ + "Arg3"));
        setArg4(_r_.getInt(_pn_ + "Arg4"));
        setClientSendNanos(_r_.getLong(_pn_ + "ClientSendNanos"));
        setNote(_r_.getString(_pn_ + "Note"));
        if (getNote() == null)
            setNote("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "RoleId", getRoleId());
        _s_.appendInt(_pn_ + "OpCode", getOpCode());
        _s_.appendInt(_pn_ + "WindowId", getWindowId());
        _s_.appendLong(_pn_ + "Arg0", getArg0());
        _s_.appendLong(_pn_ + "Arg1", getArg1());
        _s_.appendLong(_pn_ + "Arg2", getArg2());
        _s_.appendInt(_pn_ + "Arg3", getArg3());
        _s_.appendInt(_pn_ + "Arg4", getArg4());
        _s_.appendLong(_pn_ + "ClientSendNanos", getClientSendNanos());
        _s_.appendString(_pn_ + "Note", getNote());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "RoleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "OpCode", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "WindowId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Arg0", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "Arg1", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Arg2", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "Arg3", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "Arg4", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(9, "ClientSendNanos", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(10, "Note", "string", "", ""));
        return _v_;
    }
}
