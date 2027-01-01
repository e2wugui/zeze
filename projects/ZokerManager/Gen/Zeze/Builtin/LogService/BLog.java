// auto-generated @formatter:off
package Zeze.Builtin.LogService;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BLog extends Zeze.Transaction.Bean implements BLogReadOnly {
    public static final long TYPEID = 3900400357954919579L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BLog.class, TYPEID, BLog::new, Data.class, Data::new)
            .field(1, "Time", "long")
            .field(2, "Log", "string")
            .build();

    private long _Time;
    private String _Log;

    private static final java.lang.invoke.VarHandle vh_Time;
    private static final java.lang.invoke.VarHandle vh_Log;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Time = _l_.findVarHandle(BLog.class, "_Time", long.class);
            vh_Log = _l_.findVarHandle(BLog.class, "_Log", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getTime() {
        if (!isManaged())
            return _Time;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Time;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Time;
    }

    public void setTime(long _v_) {
        if (!isManaged()) {
            _Time = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_Time, _v_));
    }

    @Override
    public String getLog() {
        if (!isManaged())
            return _Log;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Log;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _Log;
    }

    public void setLog(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Log = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_Log, _v_));
    }

    public BLog() {
        _Log = "";
    }

    public BLog(long _Time_, @Nullable String _Log_) {
        _Time = _Time_;
        if (_Log_ == null)
            _Log_ = "";
        _Log = _Log_;
    }

    @Override
    public void reset() {
        setTime(0);
        setLog("");
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.LogService.BLog.Data toData() {
        var _d_ = new Zeze.Builtin.LogService.BLog.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.LogService.BLog.Data)_o_);
    }

    public void assign(BLog.Data _o_) {
        setTime(_o_._Time);
        setLog(_o_._Log);
        _unknown_ = null;
    }

    public void assign(BLog _o_) {
        if (_o_ == this)
            return;
        setTime(_o_.getTime());
        setLog(_o_.getLog());
        _unknown_ = _o_._unknown_;
    }

    public BLog copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BLog copy() {
        var _c_ = new BLog();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLog _a_, BLog _b_) {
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
        _s_.append("Zeze.Builtin.LogService.BLog: {\n");
        _s_.append(_i1_).append("Time=").append(getTime()).append(",\n");
        _s_.append(_i1_).append("Log=").append(getLog()).append('\n');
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
            long _x_ = getTime();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = getLog();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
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
            setTime(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTime(0);
        if (_i_ == 2) {
            setLog(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLog("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLog))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLog)_o_;
        if (getTime() != _b_.getTime())
            return false;
        if (!getLog().equals(_b_.getLog()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getTime() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Time = _o_.ReadLong(_t_); return true;
        case 2: _Log = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setTime(_r_.getLong(_pn_ + "Time"));
        setLog(_r_.getString(_pn_ + "Log"));
        if (getLog() == null)
            setLog("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "Time", getTime());
        _s_.appendString(_pn_ + "Log", getLog());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Time", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Log", "string", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 3900400357954919579L;

    private long _Time;
    private String _Log;

    public long getTime() {
        return _Time;
    }

    public void setTime(long _v_) {
        _Time = _v_;
    }

    public String getLog() {
        return _Log;
    }

    public void setLog(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Log = _v_;
    }

    public Data() {
        _Log = "";
    }

    public Data(long _Time_, @Nullable String _Log_) {
        _Time = _Time_;
        if (_Log_ == null)
            _Log_ = "";
        _Log = _Log_;
    }

    @Override
    public void reset() {
        _Time = 0;
        _Log = "";
    }

    @Override
    public Zeze.Builtin.LogService.BLog toBean() {
        var _b_ = new Zeze.Builtin.LogService.BLog();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BLog)_o_);
    }

    public void assign(BLog _o_) {
        _Time = _o_.getTime();
        _Log = _o_.getLog();
    }

    public void assign(BLog.Data _o_) {
        if (_o_ == this)
            return;
        _Time = _o_._Time;
        _Log = _o_._Log;
    }

    @Override
    public BLog.Data copy() {
        var _c_ = new BLog.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLog.Data _a_, BLog.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BLog.Data clone() {
        return (BLog.Data)super.clone();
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
        _s_.append("Zeze.Builtin.LogService.BLog: {\n");
        _s_.append(_i1_).append("Time=").append(_Time).append(",\n");
        _s_.append(_i1_).append("Log=").append(_Log).append('\n');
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
            long _x_ = _Time;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            String _x_ = _Log;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Time = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Time = 0;
        if (_i_ == 2) {
            _Log = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Log = "";
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLog.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLog.Data)_o_;
        if (_Time != _b_._Time)
            return false;
        if (!_Log.equals(_b_._Log))
            return false;
        return true;
    }
}
}
