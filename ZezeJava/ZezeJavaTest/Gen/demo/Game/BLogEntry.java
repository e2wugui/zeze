// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BLogEntry extends Zeze.Transaction.Bean implements BLogEntryReadOnly {
    public static final long TYPEID = -1211025095090928246L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BLogEntry.class, TYPEID, BLogEntry::new)
            .field(1, "Seq", "long")
            .field(2, "Kind", "int")
            .field(3, "ActorId", "long")
            .field(4, "Delta", "long")
            .field(5, "TimeMs", "long")
            .field(6, "Note", "string")
            .build();

    private long _Seq;
    private int _Kind;
    private long _ActorId;
    private long _Delta;
    private long _TimeMs;
    private String _Note;

    private static final java.lang.invoke.VarHandle vh_Seq;
    private static final java.lang.invoke.VarHandle vh_Kind;
    private static final java.lang.invoke.VarHandle vh_ActorId;
    private static final java.lang.invoke.VarHandle vh_Delta;
    private static final java.lang.invoke.VarHandle vh_TimeMs;
    private static final java.lang.invoke.VarHandle vh_Note;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Seq = _l_.findVarHandle(BLogEntry.class, "_Seq", long.class);
            vh_Kind = _l_.findVarHandle(BLogEntry.class, "_Kind", int.class);
            vh_ActorId = _l_.findVarHandle(BLogEntry.class, "_ActorId", long.class);
            vh_Delta = _l_.findVarHandle(BLogEntry.class, "_Delta", long.class);
            vh_TimeMs = _l_.findVarHandle(BLogEntry.class, "_TimeMs", long.class);
            vh_Note = _l_.findVarHandle(BLogEntry.class, "_Note", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getSeq() {
        if (!isManaged())
            return _Seq;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Seq;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Seq;
    }

    public void setSeq(long _v_) {
        if (!isManaged()) {
            _Seq = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_Seq, _v_));
    }

    @Override
    public int getKind() {
        if (!isManaged())
            return _Kind;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Kind;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Kind;
    }

    public void setKind(int _v_) {
        if (!isManaged()) {
            _Kind = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Kind, _v_));
    }

    @Override
    public long getActorId() {
        if (!isManaged())
            return _ActorId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ActorId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _ActorId;
    }

    public void setActorId(long _v_) {
        if (!isManaged()) {
            _ActorId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_ActorId, _v_));
    }

    @Override
    public long getDelta() {
        if (!isManaged())
            return _Delta;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Delta;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Delta;
    }

    public void setDelta(long _v_) {
        if (!isManaged()) {
            _Delta = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_Delta, _v_));
    }

    @Override
    public long getTimeMs() {
        if (!isManaged())
            return _TimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _TimeMs;
    }

    public void setTimeMs(long _v_) {
        if (!isManaged()) {
            _TimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_TimeMs, _v_));
    }

    @Override
    public String getNote() {
        if (!isManaged())
            return _Note;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Note;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 6);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 6, vh_Note, _v_));
    }

    public BLogEntry() {
        _Note = "";
    }

    public BLogEntry(long _Seq_, int _Kind_, long _ActorId_, long _Delta_, long _TimeMs_, @Nullable String _Note_) {
        _Seq = _Seq_;
        _Kind = _Kind_;
        _ActorId = _ActorId_;
        _Delta = _Delta_;
        _TimeMs = _TimeMs_;
        if (_Note_ == null)
            _Note_ = "";
        _Note = _Note_;
    }

    @Override
    public void reset() {
        setSeq(0);
        setKind(0);
        setActorId(0);
        setDelta(0);
        setTimeMs(0);
        setNote("");
        _unknown_ = null;
    }

    public void assign(BLogEntry _o_) {
        if (_o_ == this)
            return;
        setSeq(_o_.getSeq());
        setKind(_o_.getKind());
        setActorId(_o_.getActorId());
        setDelta(_o_.getDelta());
        setTimeMs(_o_.getTimeMs());
        setNote(_o_.getNote());
        _unknown_ = _o_._unknown_;
    }

    public BLogEntry copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BLogEntry copy() {
        var _c_ = new BLogEntry();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLogEntry _a_, BLogEntry _b_) {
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
        _s_.append("demo.Game.BLogEntry: {\n");
        _s_.append(_i1_).append("Seq=").append(getSeq()).append(",\n");
        _s_.append(_i1_).append("Kind=").append(getKind()).append(",\n");
        _s_.append(_i1_).append("ActorId=").append(getActorId()).append(",\n");
        _s_.append(_i1_).append("Delta=").append(getDelta()).append(",\n");
        _s_.append(_i1_).append("TimeMs=").append(getTimeMs()).append(",\n");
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
            long _x_ = getSeq();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getKind();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getActorId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getDelta();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getTimeMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getNote();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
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
            setSeq(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSeq(0);
        if (_i_ == 2) {
            setKind(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setKind(0);
        if (_i_ == 3) {
            setActorId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setActorId(0);
        if (_i_ == 4) {
            setDelta(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDelta(0);
        if (_i_ == 5) {
            setTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTimeMs(0);
        if (_i_ == 6) {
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
        if (!(_o_ instanceof BLogEntry))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLogEntry)_o_;
        if (getSeq() != _b_.getSeq())
            return false;
        if (getKind() != _b_.getKind())
            return false;
        if (getActorId() != _b_.getActorId())
            return false;
        if (getDelta() != _b_.getDelta())
            return false;
        if (getTimeMs() != _b_.getTimeMs())
            return false;
        if (!getNote().equals(_b_.getNote()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getSeq() < 0)
            return true;
        if (getKind() < 0)
            return true;
        if (getActorId() < 0)
            return true;
        if (getDelta() < 0)
            return true;
        if (getTimeMs() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Seq = _o_.ReadLong(_t_); return true;
        case 2: _Kind = _o_.ReadInt(_t_); return true;
        case 3: _ActorId = _o_.ReadLong(_t_); return true;
        case 4: _Delta = _o_.ReadLong(_t_); return true;
        case 5: _TimeMs = _o_.ReadLong(_t_); return true;
        case 6: _Note = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setSeq(_r_.getLong(_pn_ + "Seq"));
        setKind(_r_.getInt(_pn_ + "Kind"));
        setActorId(_r_.getLong(_pn_ + "ActorId"));
        setDelta(_r_.getLong(_pn_ + "Delta"));
        setTimeMs(_r_.getLong(_pn_ + "TimeMs"));
        setNote(_r_.getString(_pn_ + "Note"));
        if (getNote() == null)
            setNote("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "Seq", getSeq());
        _s_.appendInt(_pn_ + "Kind", getKind());
        _s_.appendLong(_pn_ + "ActorId", getActorId());
        _s_.appendLong(_pn_ + "Delta", getDelta());
        _s_.appendLong(_pn_ + "TimeMs", getTimeMs());
        _s_.appendString(_pn_ + "Note", getNote());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Seq", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Kind", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "ActorId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Delta", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "TimeMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Note", "string", "", ""));
        return _v_;
    }
}
