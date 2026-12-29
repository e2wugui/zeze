// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BTimerPayload extends Zeze.Transaction.Bean implements BTimerPayloadReadOnly {
    public static final long TYPEID = -657849324362804513L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BTimerPayload.class, TYPEID, BTimerPayload::new)
            .field(1, "Kind", "int")
            .field(2, "TargetId", "long")
            .field(3, "SubId", "int")
            .field(4, "Version", "long")
            .build();

    private int _Kind;
    private long _TargetId;
    private int _SubId;
    private long _Version;

    private static final java.lang.invoke.VarHandle vh_Kind;
    private static final java.lang.invoke.VarHandle vh_TargetId;
    private static final java.lang.invoke.VarHandle vh_SubId;
    private static final java.lang.invoke.VarHandle vh_Version;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Kind = _l_.findVarHandle(BTimerPayload.class, "_Kind", int.class);
            vh_TargetId = _l_.findVarHandle(BTimerPayload.class, "_TargetId", long.class);
            vh_SubId = _l_.findVarHandle(BTimerPayload.class, "_SubId", int.class);
            vh_Version = _l_.findVarHandle(BTimerPayload.class, "_Version", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getKind() {
        if (!isManaged())
            return _Kind;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Kind;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Kind;
    }

    public void setKind(int _v_) {
        if (!isManaged()) {
            _Kind = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_Kind, _v_));
    }

    @Override
    public long getTargetId() {
        if (!isManaged())
            return _TargetId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TargetId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _TargetId;
    }

    public void setTargetId(long _v_) {
        if (!isManaged()) {
            _TargetId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_TargetId, _v_));
    }

    @Override
    public int getSubId() {
        if (!isManaged())
            return _SubId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SubId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _SubId;
    }

    public void setSubId(int _v_) {
        if (!isManaged()) {
            _SubId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_SubId, _v_));
    }

    @Override
    public long getVersion() {
        if (!isManaged())
            return _Version;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Version;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Version;
    }

    public void setVersion(long _v_) {
        if (!isManaged()) {
            _Version = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_Version, _v_));
    }

    public BTimerPayload() {
    }

    public BTimerPayload(int _Kind_, long _TargetId_, int _SubId_, long _Version_) {
        _Kind = _Kind_;
        _TargetId = _TargetId_;
        _SubId = _SubId_;
        _Version = _Version_;
    }

    @Override
    public void reset() {
        setKind(0);
        setTargetId(0);
        setSubId(0);
        setVersion(0);
        _unknown_ = null;
    }

    public void assign(BTimerPayload _o_) {
        if (_o_ == this)
            return;
        setKind(_o_.getKind());
        setTargetId(_o_.getTargetId());
        setSubId(_o_.getSubId());
        setVersion(_o_.getVersion());
        _unknown_ = _o_._unknown_;
    }

    public BTimerPayload copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BTimerPayload copy() {
        var _c_ = new BTimerPayload();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BTimerPayload _a_, BTimerPayload _b_) {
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
        _s_.append("demo.Game.BTimerPayload: {\n");
        _s_.append(_i1_).append("Kind=").append(getKind()).append(",\n");
        _s_.append(_i1_).append("TargetId=").append(getTargetId()).append(",\n");
        _s_.append(_i1_).append("SubId=").append(getSubId()).append(",\n");
        _s_.append(_i1_).append("Version=").append(getVersion()).append('\n');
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
            int _x_ = getKind();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getTargetId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getSubId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getVersion();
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
            setKind(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setKind(0);
        if (_i_ == 2) {
            setTargetId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTargetId(0);
        if (_i_ == 3) {
            setSubId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSubId(0);
        if (_i_ == 4) {
            setVersion(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setVersion(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BTimerPayload))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BTimerPayload)_o_;
        if (getKind() != _b_.getKind())
            return false;
        if (getTargetId() != _b_.getTargetId())
            return false;
        if (getSubId() != _b_.getSubId())
            return false;
        if (getVersion() != _b_.getVersion())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getKind() < 0)
            return true;
        if (getTargetId() < 0)
            return true;
        if (getSubId() < 0)
            return true;
        if (getVersion() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Kind = _o_.ReadInt(_t_); return true;
        case 2: _TargetId = _o_.ReadLong(_t_); return true;
        case 3: _SubId = _o_.ReadInt(_t_); return true;
        case 4: _Version = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setKind(_r_.getInt(_pn_ + "Kind"));
        setTargetId(_r_.getLong(_pn_ + "TargetId"));
        setSubId(_r_.getInt(_pn_ + "SubId"));
        setVersion(_r_.getLong(_pn_ + "Version"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "Kind", getKind());
        _s_.appendLong(_pn_ + "TargetId", getTargetId());
        _s_.appendInt(_pn_ + "SubId", getSubId());
        _s_.appendLong(_pn_ + "Version", getVersion());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Kind", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TargetId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SubId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Version", "long", "", ""));
        return _v_;
    }
}
