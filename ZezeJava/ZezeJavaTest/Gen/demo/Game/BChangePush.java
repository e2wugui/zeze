// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BChangePush extends Zeze.Transaction.Bean implements BChangePushReadOnly {
    public static final long TYPEID = 1445794556861499550L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BChangePush.class, TYPEID, BChangePush::new)
            .field(1, "RoleId", "long")
            .field(2, "TableId", "int")
            .field(3, "ChangeState", "int")
            .field(4, "Delta", "binary")
            .build();

    private long _RoleId;
    private int _TableId;
    private int _ChangeState;
    private Zeze.Net.Binary _Delta;

    private static final java.lang.invoke.VarHandle vh_RoleId;
    private static final java.lang.invoke.VarHandle vh_TableId;
    private static final java.lang.invoke.VarHandle vh_ChangeState;
    private static final java.lang.invoke.VarHandle vh_Delta;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_RoleId = _l_.findVarHandle(BChangePush.class, "_RoleId", long.class);
            vh_TableId = _l_.findVarHandle(BChangePush.class, "_TableId", int.class);
            vh_ChangeState = _l_.findVarHandle(BChangePush.class, "_ChangeState", int.class);
            vh_Delta = _l_.findVarHandle(BChangePush.class, "_Delta", Zeze.Net.Binary.class);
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
    public int getTableId() {
        if (!isManaged())
            return _TableId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TableId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _TableId;
    }

    public void setTableId(int _v_) {
        if (!isManaged()) {
            _TableId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_TableId, _v_));
    }

    @Override
    public int getChangeState() {
        if (!isManaged())
            return _ChangeState;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ChangeState;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ChangeState;
    }

    public void setChangeState(int _v_) {
        if (!isManaged()) {
            _ChangeState = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_ChangeState, _v_));
    }

    @Override
    public Zeze.Net.Binary getDelta() {
        if (!isManaged())
            return _Delta;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Delta;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Delta;
    }

    public void setDelta(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Delta = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 4, vh_Delta, _v_));
    }

    public BChangePush() {
        _Delta = Zeze.Net.Binary.Empty;
    }

    public BChangePush(long _RoleId_, int _TableId_, int _ChangeState_, Zeze.Net.@Nullable Binary _Delta_) {
        _RoleId = _RoleId_;
        _TableId = _TableId_;
        _ChangeState = _ChangeState_;
        if (_Delta_ == null)
            _Delta_ = Zeze.Net.Binary.Empty;
        _Delta = _Delta_;
    }

    @Override
    public void reset() {
        setRoleId(0);
        setTableId(0);
        setChangeState(0);
        setDelta(Zeze.Net.Binary.Empty);
        _unknown_ = null;
    }

    public void assign(BChangePush _o_) {
        if (_o_ == this)
            return;
        setRoleId(_o_.getRoleId());
        setTableId(_o_.getTableId());
        setChangeState(_o_.getChangeState());
        setDelta(_o_.getDelta());
        _unknown_ = _o_._unknown_;
    }

    public BChangePush copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BChangePush copy() {
        var _c_ = new BChangePush();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BChangePush _a_, BChangePush _b_) {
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
        _s_.append("demo.Game.BChangePush: {\n");
        _s_.append(_i1_).append("RoleId=").append(getRoleId()).append(",\n");
        _s_.append(_i1_).append("TableId=").append(getTableId()).append(",\n");
        _s_.append(_i1_).append("ChangeState=").append(getChangeState()).append(",\n");
        _s_.append(_i1_).append("Delta=").append(getDelta()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(getDelta().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, getDelta().size());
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
            int _x_ = getTableId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getChangeState();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = getDelta();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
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
            setTableId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTableId(0);
        if (_i_ == 3) {
            setChangeState(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setChangeState(0);
        if (_i_ == 4) {
            setDelta(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDelta(Zeze.Net.Binary.Empty);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BChangePush))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BChangePush)_o_;
        if (getRoleId() != _b_.getRoleId())
            return false;
        if (getTableId() != _b_.getTableId())
            return false;
        if (getChangeState() != _b_.getChangeState())
            return false;
        if (!getDelta().equals(_b_.getDelta()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getRoleId() < 0)
            return true;
        if (getTableId() < 0)
            return true;
        if (getChangeState() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _RoleId = _o_.ReadLong(_t_); return true;
        case 2: _TableId = _o_.ReadInt(_t_); return true;
        case 3: _ChangeState = _o_.ReadInt(_t_); return true;
        case 4: _Delta = _o_.ReadBinary(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setRoleId(_r_.getLong(_pn_ + "RoleId"));
        setTableId(_r_.getInt(_pn_ + "TableId"));
        setChangeState(_r_.getInt(_pn_ + "ChangeState"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "Delta");
            setDelta(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "RoleId", getRoleId());
        _s_.appendInt(_pn_ + "TableId", getTableId());
        _s_.appendInt(_pn_ + "ChangeState", getChangeState());
        _s_.appendBinary(_pn_ + "Delta", getDelta());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "RoleId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TableId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ChangeState", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Delta", "binary", "", ""));
        return _v_;
    }
}
