// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BMove extends Zeze.Transaction.Bean implements BMoveReadOnly {
    public static final long TYPEID = 8938842985743725466L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BMove.class, TYPEID, BMove::new).data(Data.class, Data::new)
            .field(1, "roleId", "long")
            .field(2, "x", "int")
            .field(3, "y", "int")
            .field(4, "z", "int")
            .field(5, "direction", "int")
            .field(6, "speed", "int")
            .field(7, "timestamp", "long")
            .build();

    private long _roleId;
    private int _x;
    private int _y;
    private int _z;
    private int _direction;
    private int _speed;
    private long _timestamp;

    private static final java.lang.invoke.VarHandle vh_roleId;
    private static final java.lang.invoke.VarHandle vh_x;
    private static final java.lang.invoke.VarHandle vh_y;
    private static final java.lang.invoke.VarHandle vh_z;
    private static final java.lang.invoke.VarHandle vh_direction;
    private static final java.lang.invoke.VarHandle vh_speed;
    private static final java.lang.invoke.VarHandle vh_timestamp;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_roleId = _l_.findVarHandle(BMove.class, "_roleId", long.class);
            vh_x = _l_.findVarHandle(BMove.class, "_x", int.class);
            vh_y = _l_.findVarHandle(BMove.class, "_y", int.class);
            vh_z = _l_.findVarHandle(BMove.class, "_z", int.class);
            vh_direction = _l_.findVarHandle(BMove.class, "_direction", int.class);
            vh_speed = _l_.findVarHandle(BMove.class, "_speed", int.class);
            vh_timestamp = _l_.findVarHandle(BMove.class, "_timestamp", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getRoleId() {
        if (!isManaged())
            return _roleId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _roleId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _roleId;
    }

    public void setRoleId(long _v_) {
        if (!isManaged()) {
            _roleId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_roleId, _v_));
    }

    @Override
    public int getX() {
        if (!isManaged())
            return _x;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _x;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _x;
    }

    public void setX(int _v_) {
        if (!isManaged()) {
            _x = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_x, _v_));
    }

    @Override
    public int getY() {
        if (!isManaged())
            return _y;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _y;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _y;
    }

    public void setY(int _v_) {
        if (!isManaged()) {
            _y = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_y, _v_));
    }

    @Override
    public int getZ() {
        if (!isManaged())
            return _z;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _z;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _z;
    }

    public void setZ(int _v_) {
        if (!isManaged()) {
            _z = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_z, _v_));
    }

    @Override
    public int getDirection() {
        if (!isManaged())
            return _direction;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _direction;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _direction;
    }

    public void setDirection(int _v_) {
        if (!isManaged()) {
            _direction = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 5, vh_direction, _v_));
    }

    @Override
    public int getSpeed() {
        if (!isManaged())
            return _speed;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _speed;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _speed;
    }

    public void setSpeed(int _v_) {
        if (!isManaged()) {
            _speed = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_speed, _v_));
    }

    @Override
    public long getTimestamp() {
        if (!isManaged())
            return _timestamp;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _timestamp;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _timestamp;
    }

    public void setTimestamp(long _v_) {
        if (!isManaged()) {
            _timestamp = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 7, vh_timestamp, _v_));
    }

    public BMove() {
    }

    public BMove(long _roleId_, int _x_, int _y_, int _z_, int _direction_, int _speed_, long _timestamp_) {
        _roleId = _roleId_;
        _x = _x_;
        _y = _y_;
        _z = _z_;
        _direction = _direction_;
        _speed = _speed_;
        _timestamp = _timestamp_;
    }

    @Override
    public void reset() {
        setRoleId(0);
        setX(0);
        setY(0);
        setZ(0);
        setDirection(0);
        setSpeed(0);
        setTimestamp(0);
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BMove.Data toData() {
        var _d_ = new codecbench.zeze.BMove.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BMove.Data)_o_);
    }

    public void assign(BMove.Data _o_) {
        setRoleId(_o_._roleId);
        setX(_o_._x);
        setY(_o_._y);
        setZ(_o_._z);
        setDirection(_o_._direction);
        setSpeed(_o_._speed);
        setTimestamp(_o_._timestamp);
        _unknown_ = null;
    }

    public void assign(BMove _o_) {
        if (_o_ == this)
            return;
        setRoleId(_o_.getRoleId());
        setX(_o_.getX());
        setY(_o_.getY());
        setZ(_o_.getZ());
        setDirection(_o_.getDirection());
        setSpeed(_o_.getSpeed());
        setTimestamp(_o_.getTimestamp());
        _unknown_ = _o_._unknown_;
    }

    public BMove copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BMove copy() {
        var _c_ = new BMove();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMove _a_, BMove _b_) {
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
        _s_.append("codecbench.zeze.BMove: {\n");
        _s_.append(_i1_).append("roleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("x=").append(getX()).append(",\n");
        _s_.append(_i1_).append("y=").append(getY()).append(",\n");
        _s_.append(_i1_).append("z=").append(getZ()).append(",\n");
        _s_.append(_i1_).append("direction=").append(getDirection()).append(",\n");
        _s_.append(_i1_).append("speed=").append(getSpeed()).append(",\n");
        _s_.append(_i1_).append("timestamp=").append(getTimestamp()).append('\n');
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
            int _x_ = getX();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getY();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getZ();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getDirection();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getSpeed();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getTimestamp();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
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
            setX(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setX(0);
        if (_i_ == 3) {
            setY(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setY(0);
        if (_i_ == 4) {
            setZ(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setZ(0);
        if (_i_ == 5) {
            setDirection(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDirection(0);
        if (_i_ == 6) {
            setSpeed(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSpeed(0);
        if (_i_ == 7) {
            setTimestamp(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTimestamp(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMove))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMove)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (getX() != _b_.getX())
            return false;
        if (getY() != _b_.getY())
            return false;
        if (getZ() != _b_.getZ())
            return false;
        if (getDirection() != _b_.getDirection())
            return false;
        if (getSpeed() != _b_.getSpeed())
            return false;
        if (getTimestamp() != _b_.getTimestamp())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        if (getDirection() < 0)
            return true;
        if (getSpeed() < 0)
            return true;
        if (getTimestamp() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _roleId = _o_.ReadLong(_t_); return true;
        case 2: _x = _o_.ReadInt(_t_); return true;
        case 3: _y = _o_.ReadInt(_t_); return true;
        case 4: _z = _o_.ReadInt(_t_); return true;
        case 5: _direction = _o_.ReadInt(_t_); return true;
        case 6: _speed = _o_.ReadInt(_t_); return true;
        case 7: _timestamp = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "roleId"));
        setX(_r_.getInt(_pn_ + "x"));
        setY(_r_.getInt(_pn_ + "y"));
        setZ(_r_.getInt(_pn_ + "z"));
        setDirection(_r_.getInt(_pn_ + "direction"));
        setSpeed(_r_.getInt(_pn_ + "speed"));
        setTimestamp(_r_.getLong(_pn_ + "timestamp"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "roleId", getRoleId());
        _s_.appendInt(_pn_ + "x", getX());
        _s_.appendInt(_pn_ + "y", getY());
        _s_.appendInt(_pn_ + "z", getZ());
        _s_.appendInt(_pn_ + "direction", getDirection());
        _s_.appendInt(_pn_ + "speed", getSpeed());
        _s_.appendLong(_pn_ + "timestamp", getTimestamp());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "roleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "x", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "y", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "z", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "direction", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "speed", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "timestamp", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 8938842985743725466L;

    private long _roleId;
    private int _x;
    private int _y;
    private int _z;
    private int _direction;
    private int _speed;
    private long _timestamp;

    public long getRoleId() {
        return _roleId;
    }

    public void setRoleId(long _v_) {
        _roleId = _v_;
    }

    public int getX() {
        return _x;
    }

    public void setX(int _v_) {
        _x = _v_;
    }

    public int getY() {
        return _y;
    }

    public void setY(int _v_) {
        _y = _v_;
    }

    public int getZ() {
        return _z;
    }

    public void setZ(int _v_) {
        _z = _v_;
    }

    public int getDirection() {
        return _direction;
    }

    public void setDirection(int _v_) {
        _direction = _v_;
    }

    public int getSpeed() {
        return _speed;
    }

    public void setSpeed(int _v_) {
        _speed = _v_;
    }

    public long getTimestamp() {
        return _timestamp;
    }

    public void setTimestamp(long _v_) {
        _timestamp = _v_;
    }

    public Data() {
    }

    public Data(long _roleId_, int _x_, int _y_, int _z_, int _direction_, int _speed_, long _timestamp_) {
        _roleId = _roleId_;
        _x = _x_;
        _y = _y_;
        _z = _z_;
        _direction = _direction_;
        _speed = _speed_;
        _timestamp = _timestamp_;
    }

    @Override
    public void reset() {
        _roleId = 0;
        _x = 0;
        _y = 0;
        _z = 0;
        _direction = 0;
        _speed = 0;
        _timestamp = 0;
    }

    @Override
    public codecbench.zeze.BMove toBean() {
        var _b_ = new codecbench.zeze.BMove();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BMove)_o_);
    }

    public void assign(BMove _o_) {
        _roleId = _o_.getRoleId();
        _x = _o_.getX();
        _y = _o_.getY();
        _z = _o_.getZ();
        _direction = _o_.getDirection();
        _speed = _o_.getSpeed();
        _timestamp = _o_.getTimestamp();
    }

    public void assign(BMove.Data _o_) {
        if (_o_ == this)
            return;
        _roleId = _o_._roleId;
        _x = _o_._x;
        _y = _o_._y;
        _z = _o_._z;
        _direction = _o_._direction;
        _speed = _o_._speed;
        _timestamp = _o_._timestamp;
    }

    @Override
    public BMove.Data copy() {
        var _c_ = new BMove.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMove.Data _a_, BMove.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BMove.Data clone() {
        return (BMove.Data)super.clone();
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
        _s_.append("codecbench.zeze.BMove: {\n");
        _s_.append(_i1_).append("roleId=").append(_roleId).append(",\n");
        _s_.append(_i1_).append("x=").append(_x).append(",\n");
        _s_.append(_i1_).append("y=").append(_y).append(",\n");
        _s_.append(_i1_).append("z=").append(_z).append(",\n");
        _s_.append(_i1_).append("direction=").append(_direction).append(",\n");
        _s_.append(_i1_).append("speed=").append(_speed).append(",\n");
        _s_.append(_i1_).append("timestamp=").append(_timestamp).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get();
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_);
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            long _x_ = _roleId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = _x;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _y;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _z;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _direction;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = _speed;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = _timestamp;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _roleId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _roleId = 0;
        if (_i_ == 2) {
            _x = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _x = 0;
        if (_i_ == 3) {
            _y = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _y = 0;
        if (_i_ == 4) {
            _z = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _z = 0;
        if (_i_ == 5) {
            _direction = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _direction = 0;
        if (_i_ == 6) {
            _speed = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _speed = 0;
        if (_i_ == 7) {
            _timestamp = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _timestamp = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMove.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMove.Data)_o_;
        if (_roleId != _b_._roleId)
            return false;
        if (_x != _b_._x)
            return false;
        if (_y != _b_._y)
            return false;
        if (_z != _b_._z)
            return false;
        if (_direction != _b_._direction)
            return false;
        if (_speed != _b_._speed)
            return false;
        if (_timestamp != _b_._timestamp)
            return false;
        return true;
    }
}
}
