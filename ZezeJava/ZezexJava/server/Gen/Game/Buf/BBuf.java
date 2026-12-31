// auto-generated @formatter:off
package Game.Buf;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BBuf extends Zeze.Transaction.Collections.MapValueBean implements BBufReadOnly {
    public static final long TYPEID = -4634900835369009583L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BBuf.class, TYPEID, BBuf::new)
            .field(1, "Id", "int")
            .field(2, "AttachTime", "long")
            .field(3, "ContinueTime", "long")
            .field(4, "Extra", BuffPayload.class)
            .field(5, "ExpiryTimerId", "string")
            .build();

    private int _Id;
    private long _AttachTime; // 加入时间
    private long _ContinueTime; // 持续时间
    private final Game.Buf.BuffPayload _Extra; // 保存具体buf的不同属性
    private String _ExpiryTimerId;

    private static final java.lang.invoke.VarHandle vh_Id;
    private static final java.lang.invoke.VarHandle vh_AttachTime;
    private static final java.lang.invoke.VarHandle vh_ContinueTime;
    private static final java.lang.invoke.VarHandle vh_ExpiryTimerId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Id = _l_.findVarHandle(BBuf.class, "_Id", int.class);
            vh_AttachTime = _l_.findVarHandle(BBuf.class, "_AttachTime", long.class);
            vh_ContinueTime = _l_.findVarHandle(BBuf.class, "_ContinueTime", long.class);
            vh_ExpiryTimerId = _l_.findVarHandle(BBuf.class, "_ExpiryTimerId", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getId() {
        if (!isManaged())
            return _Id;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Id;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Id;
    }

    public void setId(int _v_) {
        if (!isManaged()) {
            _Id = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Id, _v_));
    }

    @Override
    public long getAttachTime() {
        if (!isManaged())
            return _AttachTime;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AttachTime;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _AttachTime;
    }

    public void setAttachTime(long _v_) {
        if (!isManaged()) {
            _AttachTime = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_AttachTime, _v_));
    }

    @Override
    public long getContinueTime() {
        if (!isManaged())
            return _ContinueTime;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ContinueTime;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ContinueTime;
    }

    public void setContinueTime(long _v_) {
        if (!isManaged()) {
            _ContinueTime = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_ContinueTime, _v_));
    }

    public Game.Buf.BuffPayload getExtra() {
        return _Extra;
    }

    public Game.Buf.BBufExtra getExtra_Game_Buf_BBufExtra() {
        return (Game.Buf.BBufExtra)_Extra.getBean();
    }

    public void setExtra(Game.Buf.BBufExtra _v_) {
        _Extra.setBean(_v_);
    }

    @Override
    public Zeze.Transaction.DynamicBeanReadOnly getExtraReadOnly() {
        return _Extra;
    }

    @Override
    public Game.Buf.BBufExtraReadOnly getExtra_Game_Buf_BBufExtraReadOnly() {
        return (Game.Buf.BBufExtra)_Extra.getBean();
    }

    @Override
    public String getExpiryTimerId() {
        if (!isManaged())
            return _ExpiryTimerId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpiryTimerId;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 5);
        return log != null ? log.stringValue() : _ExpiryTimerId;
    }

    public void setExpiryTimerId(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ExpiryTimerId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 5, vh_ExpiryTimerId, _v_));
    }

    public BBuf() {
        _Extra = new Game.Buf.BuffPayload(4);
        _ExpiryTimerId = "";
    }

    public BBuf(int _Id_, long _AttachTime_, long _ContinueTime_, @Nullable String _ExpiryTimerId_) {
        _Id = _Id_;
        _AttachTime = _AttachTime_;
        _ContinueTime = _ContinueTime_;
        _Extra = new Game.Buf.BuffPayload(4);
        if (_ExpiryTimerId_ == null)
            _ExpiryTimerId_ = "";
        _ExpiryTimerId = _ExpiryTimerId_;
    }

    @Override
    public void reset() {
        setId(0);
        setAttachTime(0);
        setContinueTime(0);
        _Extra.reset();
        setExpiryTimerId("");
        _unknown_ = null;
    }

    public void assign(BBuf _o_) {
        if (_o_ == this)
            return;
        setId(_o_.getId());
        setAttachTime(_o_.getAttachTime());
        setContinueTime(_o_.getContinueTime());
        _Extra.assign(_o_._Extra);
        setExpiryTimerId(_o_.getExpiryTimerId());
        _unknown_ = _o_._unknown_;
    }

    private BBuf(BBuf _o_) {
        setId(_o_.getId());
        setAttachTime(_o_.getAttachTime());
        setContinueTime(_o_.getContinueTime());
        _Extra = _o_._Extra.copy();
        setExpiryTimerId(_o_.getExpiryTimerId());
        _unknown_ = _o_._unknown_;
    }

    public BBuf copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BBuf copy() {
        return new BBuf(this);
    }

    public static void swap(BBuf _a_, BBuf _b_) {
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
        _s_.append("Game.Buf.BBuf: {\n");
        _s_.append(_i1_).append("Id=").append(getId()).append(",\n");
        _s_.append(_i1_).append("AttachTime=").append(getAttachTime()).append(",\n");
        _s_.append(_i1_).append("ContinueTime=").append(getContinueTime()).append(",\n");
        _s_.append(_i1_).append("Extra=");
        _Extra.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("ExpiryTimerId=").append(getExpiryTimerId()).append('\n');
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
            int _x_ = getId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getAttachTime();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getContinueTime();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = _Extra;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.DYNAMIC);
                _x_.encode(_o_);
            }
        }
        {
            String _x_ = getExpiryTimerId();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.BYTES);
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
            setId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setId(0);
        if (_i_ == 2) {
            setAttachTime(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAttachTime(0);
        if (_i_ == 3) {
            setContinueTime(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setContinueTime(0);
        if (_i_ == 4) {
            _o_.ReadDynamic(_Extra, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Extra.reset();
        if (_i_ == 5) {
            setExpiryTimerId(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpiryTimerId("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BBuf))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BBuf)_o_;
        if (getId() != _b_.getId())
            return false;
        if (getAttachTime() != _b_.getAttachTime())
            return false;
        if (getContinueTime() != _b_.getContinueTime())
            return false;
        if (!_Extra.equals(_b_._Extra))
            return false;
        if (!getExpiryTimerId().equals(_b_.getExpiryTimerId()))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Extra.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Extra.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getId() < 0)
            return true;
        if (getAttachTime() < 0)
            return true;
        if (getContinueTime() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Id = _o_.ReadInt(_t_); return true;
        case 2: _AttachTime = _o_.ReadLong(_t_); return true;
        case 3: _ContinueTime = _o_.ReadLong(_t_); return true;
        case 4: _Extra.applyDelta(_t_, _o_); return true;
        case 5: _ExpiryTimerId = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setId(_r_.getInt(_pn_ + "Id"));
        setAttachTime(_r_.getLong(_pn_ + "AttachTime"));
        setContinueTime(_r_.getLong(_pn_ + "ContinueTime"));
        Zeze.Serialize.Helper.decodeJsonDynamic(_Extra, _r_.getString(_pn_ + "Extra"));
        setExpiryTimerId(_r_.getString(_pn_ + "ExpiryTimerId"));
        if (getExpiryTimerId() == null)
            setExpiryTimerId("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Id", getId());
        _s_.appendLong(_pn_ + "AttachTime", getAttachTime());
        _s_.appendLong(_pn_ + "ContinueTime", getContinueTime());
        _s_.appendString(_pn_ + "Extra", Zeze.Serialize.Helper.encodeJson(_Extra));
        _s_.appendString(_pn_ + "ExpiryTimerId", getExpiryTimerId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Id", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "AttachTime", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ContinueTime", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Extra", "dynamic", "", "Game.Buf.BBufExtra"));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ExpiryTimerId", "string", "", ""));
        return _v_;
    }
}
