// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BClientRes extends Zeze.Transaction.Bean implements BClientResReadOnly {
    public static final long TYPEID = -5336905143445935725L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BClientRes.class, TYPEID, BClientRes::new)
            .field(1, "Code", "long")
            .field(2, "Value0", "long")
            .field(3, "Value1", "int")
            .field(4, "DispatchWaitUs", "long")
            .field(5, "ProcUs", "long")
            .field(6, "RedoCount", "int")
            .field(7, "ExtraBytes", "binary")
            .build();

    private long _Code;
    private long _Value0;
    private int _Value1;
    private long _DispatchWaitUs;
    private long _ProcUs;
    private int _RedoCount;
    private Zeze.Net.Binary _ExtraBytes;

    private static final java.lang.invoke.VarHandle vh_Code;
    private static final java.lang.invoke.VarHandle vh_Value0;
    private static final java.lang.invoke.VarHandle vh_Value1;
    private static final java.lang.invoke.VarHandle vh_DispatchWaitUs;
    private static final java.lang.invoke.VarHandle vh_ProcUs;
    private static final java.lang.invoke.VarHandle vh_RedoCount;
    private static final java.lang.invoke.VarHandle vh_ExtraBytes;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Code = _l_.findVarHandle(BClientRes.class, "_Code", long.class);
            vh_Value0 = _l_.findVarHandle(BClientRes.class, "_Value0", long.class);
            vh_Value1 = _l_.findVarHandle(BClientRes.class, "_Value1", int.class);
            vh_DispatchWaitUs = _l_.findVarHandle(BClientRes.class, "_DispatchWaitUs", long.class);
            vh_ProcUs = _l_.findVarHandle(BClientRes.class, "_ProcUs", long.class);
            vh_RedoCount = _l_.findVarHandle(BClientRes.class, "_RedoCount", int.class);
            vh_ExtraBytes = _l_.findVarHandle(BClientRes.class, "_ExtraBytes", Zeze.Net.Binary.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getCode() {
        if (!isManaged())
            return _Code;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Code;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _Code;
    }

    public void setCode(long _v_) {
        if (!isManaged()) {
            _Code = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_Code, _v_));
    }

    @Override
    public long getValue0() {
        if (!isManaged())
            return _Value0;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Value0;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Value0;
    }

    public void setValue0(long _v_) {
        if (!isManaged()) {
            _Value0 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_Value0, _v_));
    }

    @Override
    public int getValue1() {
        if (!isManaged())
            return _Value1;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Value1;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Value1;
    }

    public void setValue1(int _v_) {
        if (!isManaged()) {
            _Value1 = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_Value1, _v_));
    }

    @Override
    public long getDispatchWaitUs() {
        if (!isManaged())
            return _DispatchWaitUs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DispatchWaitUs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _DispatchWaitUs;
    }

    public void setDispatchWaitUs(long _v_) {
        if (!isManaged()) {
            _DispatchWaitUs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_DispatchWaitUs, _v_));
    }

    @Override
    public long getProcUs() {
        if (!isManaged())
            return _ProcUs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ProcUs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _ProcUs;
    }

    public void setProcUs(long _v_) {
        if (!isManaged()) {
            _ProcUs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_ProcUs, _v_));
    }

    @Override
    public int getRedoCount() {
        if (!isManaged())
            return _RedoCount;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _RedoCount;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _RedoCount;
    }

    public void setRedoCount(int _v_) {
        if (!isManaged()) {
            _RedoCount = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 6, vh_RedoCount, _v_));
    }

    @Override
    public Zeze.Net.Binary getExtraBytes() {
        if (!isManaged())
            return _ExtraBytes;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExtraBytes;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _ExtraBytes;
    }

    public void setExtraBytes(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ExtraBytes = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 7, vh_ExtraBytes, _v_));
    }

    public BClientRes() {
        _ExtraBytes = Zeze.Net.Binary.Empty;
    }

    public BClientRes(long _Code_, long _Value0_, int _Value1_, long _DispatchWaitUs_, long _ProcUs_, int _RedoCount_, Zeze.Net.@Nullable Binary _ExtraBytes_) {
        _Code = _Code_;
        _Value0 = _Value0_;
        _Value1 = _Value1_;
        _DispatchWaitUs = _DispatchWaitUs_;
        _ProcUs = _ProcUs_;
        _RedoCount = _RedoCount_;
        if (_ExtraBytes_ == null)
            _ExtraBytes_ = Zeze.Net.Binary.Empty;
        _ExtraBytes = _ExtraBytes_;
    }

    @Override
    public void reset() {
        setCode(0);
        setValue0(0);
        setValue1(0);
        setDispatchWaitUs(0);
        setProcUs(0);
        setRedoCount(0);
        setExtraBytes(Zeze.Net.Binary.Empty);
        _unknown_ = null;
    }

    public void assign(BClientRes _o_) {
        if (_o_ == this)
            return;
        setCode(_o_.getCode());
        setValue0(_o_.getValue0());
        setValue1(_o_.getValue1());
        setDispatchWaitUs(_o_.getDispatchWaitUs());
        setProcUs(_o_.getProcUs());
        setRedoCount(_o_.getRedoCount());
        setExtraBytes(_o_.getExtraBytes());
        _unknown_ = _o_._unknown_;
    }

    public BClientRes copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BClientRes copy() {
        var _c_ = new BClientRes();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BClientRes _a_, BClientRes _b_) {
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
        _s_.append("demo.Game.BClientRes: {\n");
        _s_.append(_i1_).append("Code=").append(getCode()).append(",\n");
        _s_.append(_i1_).append("Value0=").append(getValue0()).append(",\n");
        _s_.append(_i1_).append("Value1=").append(getValue1()).append(",\n");
        _s_.append(_i1_).append("DispatchWaitUs=").append(getDispatchWaitUs()).append(",\n");
        _s_.append(_i1_).append("ProcUs=").append(getProcUs()).append(",\n");
        _s_.append(_i1_).append("RedoCount=").append(getRedoCount()).append(",\n");
        _s_.append(_i1_).append("ExtraBytes=").append(getExtraBytes()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(getExtraBytes().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, getExtraBytes().size());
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
            long _x_ = getCode();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getValue0();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getValue1();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getDispatchWaitUs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getProcUs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getRedoCount();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = getExtraBytes();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.BYTES);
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
            setCode(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setCode(0);
        if (_i_ == 2) {
            setValue0(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setValue0(0);
        if (_i_ == 3) {
            setValue1(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setValue1(0);
        if (_i_ == 4) {
            setDispatchWaitUs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDispatchWaitUs(0);
        if (_i_ == 5) {
            setProcUs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setProcUs(0);
        if (_i_ == 6) {
            setRedoCount(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setRedoCount(0);
        if (_i_ == 7) {
            setExtraBytes(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExtraBytes(Zeze.Net.Binary.Empty);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BClientRes))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BClientRes)_o_;
        if (getCode() != _b_.getCode())
            return false;
        if (getValue0() != _b_.getValue0())
            return false;
        if (getValue1() != _b_.getValue1())
            return false;
        if (getDispatchWaitUs() != _b_.getDispatchWaitUs())
            return false;
        if (getProcUs() != _b_.getProcUs())
            return false;
        if (getRedoCount() != _b_.getRedoCount())
            return false;
        if (!getExtraBytes().equals(_b_.getExtraBytes()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getCode() < 0)
            return true;
        if (getValue0() < 0)
            return true;
        if (getValue1() < 0)
            return true;
        if (getDispatchWaitUs() < 0)
            return true;
        if (getProcUs() < 0)
            return true;
        if (getRedoCount() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Code = _o_.ReadLong(_t_); return true;
        case 2: _Value0 = _o_.ReadLong(_t_); return true;
        case 3: _Value1 = _o_.ReadInt(_t_); return true;
        case 4: _DispatchWaitUs = _o_.ReadLong(_t_); return true;
        case 5: _ProcUs = _o_.ReadLong(_t_); return true;
        case 6: _RedoCount = _o_.ReadInt(_t_); return true;
        case 7: _ExtraBytes = _o_.ReadBinary(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setCode(_r_.getLong(_pn_ + "Code"));
        setValue0(_r_.getLong(_pn_ + "Value0"));
        setValue1(_r_.getInt(_pn_ + "Value1"));
        setDispatchWaitUs(_r_.getLong(_pn_ + "DispatchWaitUs"));
        setProcUs(_r_.getLong(_pn_ + "ProcUs"));
        setRedoCount(_r_.getInt(_pn_ + "RedoCount"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "ExtraBytes");
            setExtraBytes(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "Code", getCode());
        _s_.appendLong(_pn_ + "Value0", getValue0());
        _s_.appendInt(_pn_ + "Value1", getValue1());
        _s_.appendLong(_pn_ + "DispatchWaitUs", getDispatchWaitUs());
        _s_.appendLong(_pn_ + "ProcUs", getProcUs());
        _s_.appendInt(_pn_ + "RedoCount", getRedoCount());
        _s_.appendBinary(_pn_ + "ExtraBytes", getExtraBytes());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Code", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Value0", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Value1", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "DispatchWaitUs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ProcUs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "RedoCount", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "ExtraBytes", "binary", "", ""));
        return _v_;
    }
}
