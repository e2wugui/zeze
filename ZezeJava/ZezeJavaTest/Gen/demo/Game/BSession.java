// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BSession extends Zeze.Transaction.Bean implements BSessionReadOnly {
    public static final long TYPEID = -2175683550594248654L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BSession.class, TYPEID, BSession::new)
            .field(1, "LastActive", "long")
            .field(2, "RoomId", "int")
            .field(3, "ConnId", "int")
            .field(4, "LoginTimeMs", "long")
            .field(5, "NodeId", "int")
            .build();

    private long _LastActive;
    private int _RoomId;
    private int _ConnId;
    private long _LoginTimeMs;
    private int _NodeId;

    private static final java.lang.invoke.VarHandle vh_LastActive;
    private static final java.lang.invoke.VarHandle vh_RoomId;
    private static final java.lang.invoke.VarHandle vh_ConnId;
    private static final java.lang.invoke.VarHandle vh_LoginTimeMs;
    private static final java.lang.invoke.VarHandle vh_NodeId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_LastActive = _l_.findVarHandle(BSession.class, "_LastActive", long.class);
            vh_RoomId = _l_.findVarHandle(BSession.class, "_RoomId", int.class);
            vh_ConnId = _l_.findVarHandle(BSession.class, "_ConnId", int.class);
            vh_LoginTimeMs = _l_.findVarHandle(BSession.class, "_LoginTimeMs", long.class);
            vh_NodeId = _l_.findVarHandle(BSession.class, "_NodeId", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getLastActive() {
        if (!isManaged())
            return _LastActive;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LastActive;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _LastActive;
    }

    public void setLastActive(long _v_) {
        if (!isManaged()) {
            _LastActive = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_LastActive, _v_));
    }

    @Override
    public int getRoomId() {
        if (!isManaged())
            return _RoomId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _RoomId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _RoomId;
    }

    public void setRoomId(int _v_) {
        if (!isManaged()) {
            _RoomId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_RoomId, _v_));
    }

    @Override
    public int getConnId() {
        if (!isManaged())
            return _ConnId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ConnId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ConnId;
    }

    public void setConnId(int _v_) {
        if (!isManaged()) {
            _ConnId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_ConnId, _v_));
    }

    @Override
    public long getLoginTimeMs() {
        if (!isManaged())
            return _LoginTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LoginTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _LoginTimeMs;
    }

    public void setLoginTimeMs(long _v_) {
        if (!isManaged()) {
            _LoginTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_LoginTimeMs, _v_));
    }

    @Override
    public int getNodeId() {
        if (!isManaged())
            return _NodeId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _NodeId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _NodeId;
    }

    public void setNodeId(int _v_) {
        if (!isManaged()) {
            _NodeId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_NodeId, _v_));
    }

    public BSession() {
    }

    public BSession(long _LastActive_, int _RoomId_, int _ConnId_, long _LoginTimeMs_, int _NodeId_) {
        _LastActive = _LastActive_;
        _RoomId = _RoomId_;
        _ConnId = _ConnId_;
        _LoginTimeMs = _LoginTimeMs_;
        _NodeId = _NodeId_;
    }

    @Override
    public void reset() {
        setLastActive(0);
        setRoomId(0);
        setConnId(0);
        setLoginTimeMs(0);
        setNodeId(0);
        _unknown_ = null;
    }

    public void assign(BSession _o_) {
        if (_o_ == this)
            return;
        setLastActive(_o_.getLastActive());
        setRoomId(_o_.getRoomId());
        setConnId(_o_.getConnId());
        setLoginTimeMs(_o_.getLoginTimeMs());
        setNodeId(_o_.getNodeId());
        _unknown_ = _o_._unknown_;
    }

    public BSession copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BSession copy() {
        var _c_ = new BSession();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BSession _a_, BSession _b_) {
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
        _s_.append("demo.Game.BSession: {\n");
        _s_.append(_i1_).append("LastActive=").append(getLastActive()).append(",\n");
        _s_.append(_i1_).append("RoomId=").append(getRoomId()).append(",\n");
        _s_.append(_i1_).append("ConnId=").append(getConnId()).append(",\n");
        _s_.append(_i1_).append("LoginTimeMs=").append(getLoginTimeMs()).append(",\n");
        _s_.append(_i1_).append("NodeId=").append(getNodeId()).append('\n');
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
            long _x_ = getLastActive();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getRoomId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getConnId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getLoginTimeMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getNodeId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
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
            setLastActive(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLastActive(0);
        if (_i_ == 2) {
            setRoomId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRoomId(0);
        if (_i_ == 3) {
            setConnId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setConnId(0);
        if (_i_ == 4) {
            setLoginTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLoginTimeMs(0);
        if (_i_ == 5) {
            setNodeId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setNodeId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSession))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSession)_o_;
        if (getLastActive() != _b_.getLastActive())
            return false;
        if (getRoomId() != _b_.getRoomId())
            return false;
        if (getConnId() != _b_.getConnId())
            return false;
        if (getLoginTimeMs() != _b_.getLoginTimeMs())
            return false;
        if (getNodeId() != _b_.getNodeId())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getLastActive() < 0)
            return true;
        if (getRoomId() < 0)
            return true;
        if (getConnId() < 0)
            return true;
        if (getLoginTimeMs() < 0)
            return true;
        if (getNodeId() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _LastActive = _o_.ReadLong(_t_); return true;
        case 2: _RoomId = _o_.ReadInt(_t_); return true;
        case 3: _ConnId = _o_.ReadInt(_t_); return true;
        case 4: _LoginTimeMs = _o_.ReadLong(_t_); return true;
        case 5: _NodeId = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setLastActive(_r_.getLong(_pn_ + "LastActive"));
        setRoomId(_r_.getInt(_pn_ + "RoomId"));
        setConnId(_r_.getInt(_pn_ + "ConnId"));
        setLoginTimeMs(_r_.getLong(_pn_ + "LoginTimeMs"));
        setNodeId(_r_.getInt(_pn_ + "NodeId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "LastActive", getLastActive());
        _s_.appendInt(_pn_ + "RoomId", getRoomId());
        _s_.appendInt(_pn_ + "ConnId", getConnId());
        _s_.appendLong(_pn_ + "LoginTimeMs", getLoginTimeMs());
        _s_.appendInt(_pn_ + "NodeId", getNodeId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "LastActive", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "RoomId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ConnId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "LoginTimeMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "NodeId", "int", "", ""));
        return _v_;
    }
}
