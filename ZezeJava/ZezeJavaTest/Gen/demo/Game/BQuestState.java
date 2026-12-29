// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BQuestState extends Zeze.Transaction.Collections.MapValueBean implements BQuestStateReadOnly {
    public static final long TYPEID = -6050575425198898871L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BQuestState.class, TYPEID, BQuestState::new)
            .field(1, "QuestId", "int")
            .field(2, "Progress", "int")
            .field(3, "Target", "int")
            .field(4, "State", "int")
            .field(5, "UpdateTimeMs", "long")
            .build();

    private int _QuestId;
    private int _Progress;
    private int _Target;
    private int _State;
    private long _UpdateTimeMs;

    private static final java.lang.invoke.VarHandle vh_QuestId;
    private static final java.lang.invoke.VarHandle vh_Progress;
    private static final java.lang.invoke.VarHandle vh_Target;
    private static final java.lang.invoke.VarHandle vh_State;
    private static final java.lang.invoke.VarHandle vh_UpdateTimeMs;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_QuestId = _l_.findVarHandle(BQuestState.class, "_QuestId", int.class);
            vh_Progress = _l_.findVarHandle(BQuestState.class, "_Progress", int.class);
            vh_Target = _l_.findVarHandle(BQuestState.class, "_Target", int.class);
            vh_State = _l_.findVarHandle(BQuestState.class, "_State", int.class);
            vh_UpdateTimeMs = _l_.findVarHandle(BQuestState.class, "_UpdateTimeMs", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getQuestId() {
        if (!isManaged())
            return _QuestId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _QuestId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _QuestId;
    }

    public void setQuestId(int _v_) {
        if (!isManaged()) {
            _QuestId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_QuestId, _v_));
    }

    @Override
    public int getProgress() {
        if (!isManaged())
            return _Progress;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Progress;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Progress;
    }

    public void setProgress(int _v_) {
        if (!isManaged()) {
            _Progress = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Progress, _v_));
    }

    @Override
    public int getTarget() {
        if (!isManaged())
            return _Target;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Target;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Target;
    }

    public void setTarget(int _v_) {
        if (!isManaged()) {
            _Target = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_Target, _v_));
    }

    @Override
    public int getState() {
        if (!isManaged())
            return _State;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _State;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _State;
    }

    public void setState(int _v_) {
        if (!isManaged()) {
            _State = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 4, vh_State, _v_));
    }

    @Override
    public long getUpdateTimeMs() {
        if (!isManaged())
            return _UpdateTimeMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _UpdateTimeMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _UpdateTimeMs;
    }

    public void setUpdateTimeMs(long _v_) {
        if (!isManaged()) {
            _UpdateTimeMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_UpdateTimeMs, _v_));
    }

    public BQuestState() {
    }

    public BQuestState(int _QuestId_, int _Progress_, int _Target_, int _State_, long _UpdateTimeMs_) {
        _QuestId = _QuestId_;
        _Progress = _Progress_;
        _Target = _Target_;
        _State = _State_;
        _UpdateTimeMs = _UpdateTimeMs_;
    }

    @Override
    public void reset() {
        setQuestId(0);
        setProgress(0);
        setTarget(0);
        setState(0);
        setUpdateTimeMs(0);
        _unknown_ = null;
    }

    public void assign(BQuestState _o_) {
        if (_o_ == this)
            return;
        setQuestId(_o_.getQuestId());
        setProgress(_o_.getProgress());
        setTarget(_o_.getTarget());
        setState(_o_.getState());
        setUpdateTimeMs(_o_.getUpdateTimeMs());
        _unknown_ = _o_._unknown_;
    }

    public BQuestState copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BQuestState copy() {
        var _c_ = new BQuestState();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BQuestState _a_, BQuestState _b_) {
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
        _s_.append("demo.Game.BQuestState: {\n");
        _s_.append(_i1_).append("QuestId=").append(getQuestId()).append(",\n");
        _s_.append(_i1_).append("Progress=").append(getProgress()).append(",\n");
        _s_.append(_i1_).append("Target=").append(getTarget()).append(",\n");
        _s_.append(_i1_).append("State=").append(getState()).append(",\n");
        _s_.append(_i1_).append("UpdateTimeMs=").append(getUpdateTimeMs()).append('\n');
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
            int _x_ = getQuestId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getProgress();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getTarget();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getState();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getUpdateTimeMs();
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
            setQuestId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setQuestId(0);
        if (_i_ == 2) {
            setProgress(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setProgress(0);
        if (_i_ == 3) {
            setTarget(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTarget(0);
        if (_i_ == 4) {
            setState(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setState(0);
        if (_i_ == 5) {
            setUpdateTimeMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setUpdateTimeMs(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BQuestState))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BQuestState)_o_;
        if (getQuestId() != _b_.getQuestId())
            return false;
        if (getProgress() != _b_.getProgress())
            return false;
        if (getTarget() != _b_.getTarget())
            return false;
        if (getState() != _b_.getState())
            return false;
        if (getUpdateTimeMs() != _b_.getUpdateTimeMs())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getQuestId() < 0)
            return true;
        if (getProgress() < 0)
            return true;
        if (getTarget() < 0)
            return true;
        if (getState() < 0)
            return true;
        if (getUpdateTimeMs() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _QuestId = _o_.ReadInt(_t_); return true;
        case 2: _Progress = _o_.ReadInt(_t_); return true;
        case 3: _Target = _o_.ReadInt(_t_); return true;
        case 4: _State = _o_.ReadInt(_t_); return true;
        case 5: _UpdateTimeMs = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setQuestId(_r_.getInt(_pn_ + "QuestId"));
        setProgress(_r_.getInt(_pn_ + "Progress"));
        setTarget(_r_.getInt(_pn_ + "Target"));
        setState(_r_.getInt(_pn_ + "State"));
        setUpdateTimeMs(_r_.getLong(_pn_ + "UpdateTimeMs"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "QuestId", getQuestId());
        _s_.appendInt(_pn_ + "Progress", getProgress());
        _s_.appendInt(_pn_ + "Target", getTarget());
        _s_.appendInt(_pn_ + "State", getState());
        _s_.appendLong(_pn_ + "UpdateTimeMs", getUpdateTimeMs());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "QuestId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Progress", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Target", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "State", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "UpdateTimeMs", "long", "", ""));
        return _v_;
    }
}
