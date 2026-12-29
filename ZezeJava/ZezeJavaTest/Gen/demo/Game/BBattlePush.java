// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BBattlePush extends Zeze.Transaction.Bean implements BBattlePushReadOnly {
    public static final long TYPEID = -7554038517639440058L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BBattlePush.class, TYPEID, BBattlePush::new)
            .field(1, "RoomId", "int")
            .field(2, "TickSeq", "long")
            .field(3, "AliveMonsters", "int")
            .field(4, "Hp0", "int")
            .field(5, "Hp1", "int")
            .field(6, "Hp2", "int")
            .field(7, "Hp3", "int")
            .field(8, "RoleId", "long")
            .build();

    private int _RoomId;
    private long _TickSeq;
    private int _AliveMonsters;
    private int _Hp0;
    private int _Hp1;
    private int _Hp2;
    private int _Hp3;
    private long _RoleId;

    private static final java.lang.invoke.VarHandle vh_RoomId;
    private static final java.lang.invoke.VarHandle vh_TickSeq;
    private static final java.lang.invoke.VarHandle vh_AliveMonsters;
    private static final java.lang.invoke.VarHandle vh_Hp0;
    private static final java.lang.invoke.VarHandle vh_Hp1;
    private static final java.lang.invoke.VarHandle vh_Hp2;
    private static final java.lang.invoke.VarHandle vh_Hp3;
    private static final java.lang.invoke.VarHandle vh_RoleId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_RoomId = _l_.findVarHandle(BBattlePush.class, "_RoomId", int.class);
            vh_TickSeq = _l_.findVarHandle(BBattlePush.class, "_TickSeq", long.class);
            vh_AliveMonsters = _l_.findVarHandle(BBattlePush.class, "_AliveMonsters", int.class);
            vh_Hp0 = _l_.findVarHandle(BBattlePush.class, "_Hp0", int.class);
            vh_Hp1 = _l_.findVarHandle(BBattlePush.class, "_Hp1", int.class);
            vh_Hp2 = _l_.findVarHandle(BBattlePush.class, "_Hp2", int.class);
            vh_Hp3 = _l_.findVarHandle(BBattlePush.class, "_Hp3", int.class);
            vh_RoleId = _l_.findVarHandle(BBattlePush.class, "_RoleId", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getRoomId() {
        if (!isManaged())
            return _RoomId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _RoomId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _RoomId;
    }

    public void setRoomId(int _v_) {
        if (!isManaged()) {
            _RoomId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_RoomId, _v_));
    }

    @Override
    public long getTickSeq() {
        if (!isManaged())
            return _TickSeq;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TickSeq;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _TickSeq;
    }

    public void setTickSeq(long _v_) {
        if (!isManaged()) {
            _TickSeq = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_TickSeq, _v_));
    }

    @Override
    public int getAliveMonsters() {
        if (!isManaged())
            return _AliveMonsters;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AliveMonsters;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _AliveMonsters;
    }

    public void setAliveMonsters(int _v_) {
        if (!isManaged()) {
            _AliveMonsters = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_AliveMonsters, _v_));
    }

    @Override
    public int getHp0() {
        if (!isManaged())
            return _Hp0;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Hp0;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Hp0;
    }

    public void setHp0(int _v_) {
        if (!isManaged()) {
            _Hp0 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_Hp0, _v_));
    }

    @Override
    public int getHp1() {
        if (!isManaged())
            return _Hp1;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Hp1;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _Hp1;
    }

    public void setHp1(int _v_) {
        if (!isManaged()) {
            _Hp1 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_Hp1, _v_));
    }

    @Override
    public int getHp2() {
        if (!isManaged())
            return _Hp2;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Hp2;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _Hp2;
    }

    public void setHp2(int _v_) {
        if (!isManaged()) {
            _Hp2 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_Hp2, _v_));
    }

    @Override
    public int getHp3() {
        if (!isManaged())
            return _Hp3;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Hp3;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _Hp3;
    }

    public void setHp3(int _v_) {
        if (!isManaged()) {
            _Hp3 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 7, vh_Hp3, _v_));
    }

    @Override
    public long getRoleId() {
        if (!isManaged())
            return _RoleId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _RoleId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 8);
        return log != null ? log.value : _RoleId;
    }

    public void setRoleId(long _v_) {
        if (!isManaged()) {
            _RoleId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 8, vh_RoleId, _v_));
    }

    public BBattlePush() {
    }

    public BBattlePush(int _RoomId_, long _TickSeq_, int _AliveMonsters_, int _Hp0_, int _Hp1_, int _Hp2_, int _Hp3_, long _RoleId_) {
        _RoomId = _RoomId_;
        _TickSeq = _TickSeq_;
        _AliveMonsters = _AliveMonsters_;
        _Hp0 = _Hp0_;
        _Hp1 = _Hp1_;
        _Hp2 = _Hp2_;
        _Hp3 = _Hp3_;
        _RoleId = _RoleId_;
    }

    @Override
    public void reset() {
        setRoomId(0);
        setTickSeq(0);
        setAliveMonsters(0);
        setHp0(0);
        setHp1(0);
        setHp2(0);
        setHp3(0);
        setRoleId(0);
        _unknown_ = null;
    }

    public void assign(BBattlePush _o_) {
        if (_o_ == this)
            return;
        setRoomId(_o_.getRoomId());
        setTickSeq(_o_.getTickSeq());
        setAliveMonsters(_o_.getAliveMonsters());
        setHp0(_o_.getHp0());
        setHp1(_o_.getHp1());
        setHp2(_o_.getHp2());
        setHp3(_o_.getHp3());
        setRoleId(_o_.getRoleId());
        _unknown_ = _o_._unknown_;
    }

    public BBattlePush copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BBattlePush copy() {
        var _c_ = new BBattlePush();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BBattlePush _a_, BBattlePush _b_) {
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
        _s_.append("demo.Game.BBattlePush: {\n");
        _s_.append(_i1_).append("RoomId=").append(getRoomId()).append(",\n");
        _s_.append(_i1_).append("TickSeq=").append(getTickSeq()).append(",\n");
        _s_.append(_i1_).append("AliveMonsters=").append(getAliveMonsters()).append(",\n");
        _s_.append(_i1_).append("Hp0=").append(getHp0()).append(",\n");
        _s_.append(_i1_).append("Hp1=").append(getHp1()).append(",\n");
        _s_.append(_i1_).append("Hp2=").append(getHp2()).append(",\n");
        _s_.append(_i1_).append("Hp3=").append(getHp3()).append(",\n");
        _s_.append(_i1_).append("RoleId=").append(getRoleId()).append('\n');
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
            int _x_ = getRoomId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getTickSeq();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getAliveMonsters();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getHp0();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getHp1();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getHp2();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getHp3();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getRoleId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 8, ByteBuffer.INTEGER);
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
            setRoomId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRoomId(0);
        if (_i_ == 2) {
            setTickSeq(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTickSeq(0);
        if (_i_ == 3) {
            setAliveMonsters(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAliveMonsters(0);
        if (_i_ == 4) {
            setHp0(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHp0(0);
        if (_i_ == 5) {
            setHp1(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHp1(0);
        if (_i_ == 6) {
            setHp2(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHp2(0);
        if (_i_ == 7) {
            setHp3(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setHp3(0);
        if (_i_ == 8) {
            setRoleId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRoleId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BBattlePush))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BBattlePush)_o_;
        if (getRoomId() != _b_.getRoomId())
            return false;
        if (getTickSeq() != _b_.getTickSeq())
            return false;
        if (getAliveMonsters() != _b_.getAliveMonsters())
            return false;
        if (getHp0() != _b_.getHp0())
            return false;
        if (getHp1() != _b_.getHp1())
            return false;
        if (getHp2() != _b_.getHp2())
            return false;
        if (getHp3() != _b_.getHp3())
            return false;
        if (getRoleId() != _b_.getRoleId())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getRoomId() < 0)
            return true;
        if (getTickSeq() < 0)
            return true;
        if (getAliveMonsters() < 0)
            return true;
        if (getHp0() < 0)
            return true;
        if (getHp1() < 0)
            return true;
        if (getHp2() < 0)
            return true;
        if (getHp3() < 0)
            return true;
        if (getRoleId() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _RoomId = _o_.ReadInt(_t_); return true;
        case 2: _TickSeq = _o_.ReadLong(_t_); return true;
        case 3: _AliveMonsters = _o_.ReadInt(_t_); return true;
        case 4: _Hp0 = _o_.ReadInt(_t_); return true;
        case 5: _Hp1 = _o_.ReadInt(_t_); return true;
        case 6: _Hp2 = _o_.ReadInt(_t_); return true;
        case 7: _Hp3 = _o_.ReadInt(_t_); return true;
        case 8: _RoleId = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setRoomId(_r_.getInt(_pn_ + "RoomId"));
        setTickSeq(_r_.getLong(_pn_ + "TickSeq"));
        setAliveMonsters(_r_.getInt(_pn_ + "AliveMonsters"));
        setHp0(_r_.getInt(_pn_ + "Hp0"));
        setHp1(_r_.getInt(_pn_ + "Hp1"));
        setHp2(_r_.getInt(_pn_ + "Hp2"));
        setHp3(_r_.getInt(_pn_ + "Hp3"));
        setRoleId(_r_.getLong(_pn_ + "RoleId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "RoomId", getRoomId());
        _s_.appendLong(_pn_ + "TickSeq", getTickSeq());
        _s_.appendInt(_pn_ + "AliveMonsters", getAliveMonsters());
        _s_.appendInt(_pn_ + "Hp0", getHp0());
        _s_.appendInt(_pn_ + "Hp1", getHp1());
        _s_.appendInt(_pn_ + "Hp2", getHp2());
        _s_.appendInt(_pn_ + "Hp3", getHp3());
        _s_.appendLong(_pn_ + "RoleId", getRoleId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "RoomId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TickSeq", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "AliveMonsters", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Hp0", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "Hp1", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Hp2", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "Hp3", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(8, "RoleId", "long", "", ""));
        return _v_;
    }
}
