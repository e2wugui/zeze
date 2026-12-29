// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BFriendInfo extends Zeze.Transaction.Collections.MapValueBean implements BFriendInfoReadOnly {
    public static final long TYPEID = 9041822842771478332L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BFriendInfo.class, TYPEID, BFriendInfo::new)
            .field(1, "FriendId", "long")
            .field(2, "Intimacy", "int")
            .field(3, "GroupId", "int")
            .field(4, "Remark", "string")
            .field(5, "AddTimeMs", "long")
            .build();

    private long _FriendId;
    private int _Intimacy;
    private int _GroupId;
    private String _Remark;
    private long _AddTimeMs;

    private static final java.lang.invoke.VarHandle vh_FriendId;
    private static final java.lang.invoke.VarHandle vh_Intimacy;
    private static final java.lang.invoke.VarHandle vh_GroupId;
    private static final java.lang.invoke.VarHandle vh_Remark;
    private static final java.lang.invoke.VarHandle vh_AddTimeMs;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_FriendId = _l_.findVarHandle(BFriendInfo.class, "_FriendId", long.class);
            vh_Intimacy = _l_.findVarHandle(BFriendInfo.class, "_Intimacy", int.class);
            vh_GroupId = _l_.findVarHandle(BFriendInfo.class, "_GroupId", int.class);
            vh_Remark = _l_.findVarHandle(BFriendInfo.class, "_Remark", String.class);
            vh_AddTimeMs = _l_.findVarHandle(BFriendInfo.class, "_AddTimeMs", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getFriendId() {
        if (!isManaged())
            return _FriendId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _FriendId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _FriendId;
    }

    public void setFriendId(long _v_) {
        if (!isManaged()) {
            _FriendId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_FriendId, _v_));
    }

    @Override
    public int getIntimacy() {
        if (!isManaged())
            return _Intimacy;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Intimacy;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Intimacy;
    }

    public void setIntimacy(int _v_) {
        if (!isManaged()) {
            _Intimacy = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Intimacy, _v_));
    }

    @Override
    public int getGroupId() {
        if (!isManaged())
            return _GroupId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _GroupId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _GroupId;
    }

    public void setGroupId(int _v_) {
        if (!isManaged()) {
            _GroupId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_GroupId, _v_));
    }

    @Override
    public String getRemark() {
        if (!isManaged())
            return _Remark;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Remark;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 4);
        return log != null ? log.stringValue() : _Remark;
    }

    public void setRemark(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Remark = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 4, vh_Remark, _v_));
    }

    @Override
    public long getAddTimeMs() {
        if (!isManaged())
            return _AddTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AddTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _AddTimeMs;
    }

    public void setAddTimeMs(long _v_) {
        if (!isManaged()) {
            _AddTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_AddTimeMs, _v_));
    }

    public BFriendInfo() {
        _Remark = "";
    }

    public BFriendInfo(long _FriendId_, int _Intimacy_, int _GroupId_, @Nullable String _Remark_, long _AddTimeMs_) {
        _FriendId = _FriendId_;
        _Intimacy = _Intimacy_;
        _GroupId = _GroupId_;
        if (_Remark_ == null)
            _Remark_ = "";
        _Remark = _Remark_;
        _AddTimeMs = _AddTimeMs_;
    }

    @Override
    public void reset() {
        setFriendId(0);
        setIntimacy(0);
        setGroupId(0);
        setRemark("");
        setAddTimeMs(0);
        _unknown_ = null;
    }

    public void assign(BFriendInfo _o_) {
        if (_o_ == this)
            return;
        setFriendId(_o_.getFriendId());
        setIntimacy(_o_.getIntimacy());
        setGroupId(_o_.getGroupId());
        setRemark(_o_.getRemark());
        setAddTimeMs(_o_.getAddTimeMs());
        _unknown_ = _o_._unknown_;
    }

    public BFriendInfo copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BFriendInfo copy() {
        var _c_ = new BFriendInfo();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BFriendInfo _a_, BFriendInfo _b_) {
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
        _s_.append("demo.Game.BFriendInfo: {\n");
        _s_.append(_i1_).append("FriendId=").append(getFriendId()).append(",\n");
        _s_.append(_i1_).append("Intimacy=").append(getIntimacy()).append(",\n");
        _s_.append(_i1_).append("GroupId=").append(getGroupId()).append(",\n");
        _s_.append(_i1_).append("Remark=").append(getRemark()).append(",\n");
        _s_.append(_i1_).append("AddTimeMs=").append(getAddTimeMs()).append('\n');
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
            long _x_ = getFriendId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getIntimacy();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getGroupId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getRemark();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            long _x_ = getAddTimeMs();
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
            setFriendId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setFriendId(0);
        if (_i_ == 2) {
            setIntimacy(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setIntimacy(0);
        if (_i_ == 3) {
            setGroupId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setGroupId(0);
        if (_i_ == 4) {
            setRemark(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRemark("");
        if (_i_ == 5) {
            setAddTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAddTimeMs(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BFriendInfo))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BFriendInfo)_o_;
        if (getFriendId() != _b_.getFriendId())
            return false;
        if (getIntimacy() != _b_.getIntimacy())
            return false;
        if (getGroupId() != _b_.getGroupId())
            return false;
        if (!getRemark().equals(_b_.getRemark()))
            return false;
        if (getAddTimeMs() != _b_.getAddTimeMs())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getFriendId() < 0)
            return true;
        if (getIntimacy() < 0)
            return true;
        if (getGroupId() < 0)
            return true;
        if (getAddTimeMs() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _FriendId = _o_.ReadLong(_t_); return true;
        case 2: _Intimacy = _o_.ReadInt(_t_); return true;
        case 3: _GroupId = _o_.ReadInt(_t_); return true;
        case 4: _Remark = _o_.ReadString(_t_); return true;
        case 5: _AddTimeMs = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setFriendId(_r_.getLong(_pn_ + "FriendId"));
        setIntimacy(_r_.getInt(_pn_ + "Intimacy"));
        setGroupId(_r_.getInt(_pn_ + "GroupId"));
        setRemark(_r_.getString(_pn_ + "Remark"));
        if (getRemark() == null)
            setRemark("");
        setAddTimeMs(_r_.getLong(_pn_ + "AddTimeMs"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "FriendId", getFriendId());
        _s_.appendInt(_pn_ + "Intimacy", getIntimacy());
        _s_.appendInt(_pn_ + "GroupId", getGroupId());
        _s_.appendString(_pn_ + "Remark", getRemark());
        _s_.appendLong(_pn_ + "AddTimeMs", getAddTimeMs());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "FriendId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Intimacy", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "GroupId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Remark", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "AddTimeMs", "long", "", ""));
        return _v_;
    }
}
