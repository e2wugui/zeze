// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BWalk extends Zeze.Transaction.Bean implements BWalkReadOnly {
    public static final long TYPEID = 2689376469133093665L;

    private Zeze.Net.Binary _ExclusiveStartKey;
    private int _ProposeLimit;
    private boolean _Desc;
    private Zeze.Net.Binary _Prefix;
    private boolean _VerifyBucketMeta;
    private Zeze.Net.Binary _ExpectedKeyFirst;
    private Zeze.Net.Binary _ExpectedKeyLast;

    private static final java.lang.invoke.VarHandle vh_ExclusiveStartKey;
    private static final java.lang.invoke.VarHandle vh_ProposeLimit;
    private static final java.lang.invoke.VarHandle vh_Desc;
    private static final java.lang.invoke.VarHandle vh_Prefix;
    private static final java.lang.invoke.VarHandle vh_VerifyBucketMeta;
    private static final java.lang.invoke.VarHandle vh_ExpectedKeyFirst;
    private static final java.lang.invoke.VarHandle vh_ExpectedKeyLast;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ExclusiveStartKey = _l_.findVarHandle(BWalk.class, "_ExclusiveStartKey", Zeze.Net.Binary.class);
            vh_ProposeLimit = _l_.findVarHandle(BWalk.class, "_ProposeLimit", int.class);
            vh_Desc = _l_.findVarHandle(BWalk.class, "_Desc", boolean.class);
            vh_Prefix = _l_.findVarHandle(BWalk.class, "_Prefix", Zeze.Net.Binary.class);
            vh_VerifyBucketMeta = _l_.findVarHandle(BWalk.class, "_VerifyBucketMeta", boolean.class);
            vh_ExpectedKeyFirst = _l_.findVarHandle(BWalk.class, "_ExpectedKeyFirst", Zeze.Net.Binary.class);
            vh_ExpectedKeyLast = _l_.findVarHandle(BWalk.class, "_ExpectedKeyLast", Zeze.Net.Binary.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public Zeze.Net.Binary getExclusiveStartKey() {
        if (!isManaged())
            return _ExclusiveStartKey;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExclusiveStartKey;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _ExclusiveStartKey;
    }

    public void setExclusiveStartKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ExclusiveStartKey = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 1, vh_ExclusiveStartKey, _v_));
    }

    @Override
    public int getProposeLimit() {
        if (!isManaged())
            return _ProposeLimit;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ProposeLimit;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _ProposeLimit;
    }

    public void setProposeLimit(int _v_) {
        if (!isManaged()) {
            _ProposeLimit = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_ProposeLimit, _v_));
    }

    @Override
    public boolean isDesc() {
        if (!isManaged())
            return _Desc;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Desc;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Desc;
    }

    public void setDesc(boolean _v_) {
        if (!isManaged()) {
            _Desc = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 3, vh_Desc, _v_));
    }

    @Override
    public Zeze.Net.Binary getPrefix() {
        if (!isManaged())
            return _Prefix;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Prefix;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _Prefix;
    }

    public void setPrefix(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Prefix = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 4, vh_Prefix, _v_));
    }

    @Override
    public boolean isVerifyBucketMeta() {
        if (!isManaged())
            return _VerifyBucketMeta;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _VerifyBucketMeta;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _VerifyBucketMeta;
    }

    public void setVerifyBucketMeta(boolean _v_) {
        if (!isManaged()) {
            _VerifyBucketMeta = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 5, vh_VerifyBucketMeta, _v_));
    }

    @Override
    public Zeze.Net.Binary getExpectedKeyFirst() {
        if (!isManaged())
            return _ExpectedKeyFirst;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpectedKeyFirst;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 6);
        return log != null ? log.value : _ExpectedKeyFirst;
    }

    public void setExpectedKeyFirst(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ExpectedKeyFirst = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 6, vh_ExpectedKeyFirst, _v_));
    }

    @Override
    public Zeze.Net.Binary getExpectedKeyLast() {
        if (!isManaged())
            return _ExpectedKeyLast;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpectedKeyLast;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _ExpectedKeyLast;
    }

    public void setExpectedKeyLast(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _ExpectedKeyLast = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 7, vh_ExpectedKeyLast, _v_));
    }

    @SuppressWarnings("deprecation")
    public BWalk() {
        _ExclusiveStartKey = Zeze.Net.Binary.Empty;
        _Prefix = Zeze.Net.Binary.Empty;
        _ExpectedKeyFirst = Zeze.Net.Binary.Empty;
        _ExpectedKeyLast = Zeze.Net.Binary.Empty;
    }

    @SuppressWarnings("deprecation")
    public BWalk(Zeze.Net.@Nullable Binary _ExclusiveStartKey_, int _ProposeLimit_, boolean _Desc_, Zeze.Net.@Nullable Binary _Prefix_, boolean _VerifyBucketMeta_, Zeze.Net.@Nullable Binary _ExpectedKeyFirst_, Zeze.Net.@Nullable Binary _ExpectedKeyLast_) {
        if (_ExclusiveStartKey_ == null)
            _ExclusiveStartKey_ = Zeze.Net.Binary.Empty;
        _ExclusiveStartKey = _ExclusiveStartKey_;
        _ProposeLimit = _ProposeLimit_;
        _Desc = _Desc_;
        if (_Prefix_ == null)
            _Prefix_ = Zeze.Net.Binary.Empty;
        _Prefix = _Prefix_;
        _VerifyBucketMeta = _VerifyBucketMeta_;
        if (_ExpectedKeyFirst_ == null)
            _ExpectedKeyFirst_ = Zeze.Net.Binary.Empty;
        _ExpectedKeyFirst = _ExpectedKeyFirst_;
        if (_ExpectedKeyLast_ == null)
            _ExpectedKeyLast_ = Zeze.Net.Binary.Empty;
        _ExpectedKeyLast = _ExpectedKeyLast_;
    }

    @Override
    public void reset() {
        setExclusiveStartKey(Zeze.Net.Binary.Empty);
        setProposeLimit(0);
        setDesc(false);
        setPrefix(Zeze.Net.Binary.Empty);
        setVerifyBucketMeta(false);
        setExpectedKeyFirst(Zeze.Net.Binary.Empty);
        setExpectedKeyLast(Zeze.Net.Binary.Empty);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BWalk.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BWalk.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BWalk.Data)_o_);
    }

    public void assign(BWalk.Data _o_) {
        setExclusiveStartKey(_o_._ExclusiveStartKey);
        setProposeLimit(_o_._ProposeLimit);
        setDesc(_o_._Desc);
        setPrefix(_o_._Prefix);
        setVerifyBucketMeta(_o_._VerifyBucketMeta);
        setExpectedKeyFirst(_o_._ExpectedKeyFirst);
        setExpectedKeyLast(_o_._ExpectedKeyLast);
        _unknown_ = null;
    }

    public void assign(BWalk _o_) {
        setExclusiveStartKey(_o_.getExclusiveStartKey());
        setProposeLimit(_o_.getProposeLimit());
        setDesc(_o_.isDesc());
        setPrefix(_o_.getPrefix());
        setVerifyBucketMeta(_o_.isVerifyBucketMeta());
        setExpectedKeyFirst(_o_.getExpectedKeyFirst());
        setExpectedKeyLast(_o_.getExpectedKeyLast());
        _unknown_ = _o_._unknown_;
    }

    public BWalk copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BWalk copy() {
        var _c_ = new BWalk();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BWalk _a_, BWalk _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.BWalk: {\n");
        _s_.append(_i1_).append("ExclusiveStartKey=").append(getExclusiveStartKey()).append(",\n");
        _s_.append(_i1_).append("ProposeLimit=").append(getProposeLimit()).append(",\n");
        _s_.append(_i1_).append("Desc=").append(isDesc()).append(",\n");
        _s_.append(_i1_).append("Prefix=").append(getPrefix()).append(",\n");
        _s_.append(_i1_).append("VerifyBucketMeta=").append(isVerifyBucketMeta()).append(",\n");
        _s_.append(_i1_).append("ExpectedKeyFirst=").append(getExpectedKeyFirst()).append(",\n");
        _s_.append(_i1_).append("ExpectedKeyLast=").append(getExpectedKeyLast()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static int _PRE_ALLOC_SIZE_ = 16;

    @Override
    public int preAllocSize() {
        return ByteBuffer.addPreAllocSize(_PRE_ALLOC_SIZE_, (long)getExclusiveStartKey().size() + getPrefix().size() + getExpectedKeyFirst().size() + getExpectedKeyLast().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        long _k_ = (long)getExclusiveStartKey().size() + getPrefix().size() + getExpectedKeyFirst().size() + getExpectedKeyLast().size();
        _PRE_ALLOC_SIZE_ = ByteBuffer.updatePreAllocSize(_PRE_ALLOC_SIZE_, (int)Math.max(_s_ - _k_, 0L));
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
            var _x_ = getExclusiveStartKey();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            int _x_ = getProposeLimit();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = isDesc();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = getPrefix();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            boolean _x_ = isVerifyBucketMeta();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = getExpectedKeyFirst();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            var _x_ = getExpectedKeyLast();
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
            setExclusiveStartKey(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExclusiveStartKey(Zeze.Net.Binary.Empty);
        if (_i_ == 2) {
            setProposeLimit(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setProposeLimit(0);
        if (_i_ == 3) {
            setDesc(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDesc(false);
        if (_i_ == 4) {
            setPrefix(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setPrefix(Zeze.Net.Binary.Empty);
        if (_i_ == 5) {
            setVerifyBucketMeta(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setVerifyBucketMeta(false);
        if (_i_ == 6) {
            setExpectedKeyFirst(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpectedKeyFirst(Zeze.Net.Binary.Empty);
        if (_i_ == 7) {
            setExpectedKeyLast(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpectedKeyLast(Zeze.Net.Binary.Empty);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BWalk))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BWalk)_o_;
        if (!getExclusiveStartKey().equals(_b_.getExclusiveStartKey()))
            return false;
        if (getProposeLimit() != _b_.getProposeLimit())
            return false;
        if (isDesc() != _b_.isDesc())
            return false;
        if (!getPrefix().equals(_b_.getPrefix()))
            return false;
        if (isVerifyBucketMeta() != _b_.isVerifyBucketMeta())
            return false;
        if (!getExpectedKeyFirst().equals(_b_.getExpectedKeyFirst()))
            return false;
        if (!getExpectedKeyLast().equals(_b_.getExpectedKeyLast()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getProposeLimit() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ExclusiveStartKey = _o_.ReadBinary(_t_); return true;
        case 2: _ProposeLimit = _o_.ReadInt(_t_); return true;
        case 3: _Desc = _o_.ReadBool(_t_); return true;
        case 4: _Prefix = _o_.ReadBinary(_t_); return true;
        case 5: _VerifyBucketMeta = _o_.ReadBool(_t_); return true;
        case 6: _ExpectedKeyFirst = _o_.ReadBinary(_t_); return true;
        case 7: _ExpectedKeyLast = _o_.ReadBinary(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        {
            var _bytes_ = _r_.getBytes(_pn_ + "ExclusiveStartKey");
            setExclusiveStartKey(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        setProposeLimit(_r_.getInt(_pn_ + "ProposeLimit"));
        setDesc(_r_.getBoolean(_pn_ + "Desc"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "Prefix");
            setPrefix(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        setVerifyBucketMeta(_r_.getBoolean(_pn_ + "VerifyBucketMeta"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "ExpectedKeyFirst");
            setExpectedKeyFirst(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        {
            var _bytes_ = _r_.getBytes(_pn_ + "ExpectedKeyLast");
            setExpectedKeyLast(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendBinary(_pn_ + "ExclusiveStartKey", getExclusiveStartKey());
        _s_.appendInt(_pn_ + "ProposeLimit", getProposeLimit());
        _s_.appendBoolean(_pn_ + "Desc", isDesc());
        _s_.appendBinary(_pn_ + "Prefix", getPrefix());
        _s_.appendBoolean(_pn_ + "VerifyBucketMeta", isVerifyBucketMeta());
        _s_.appendBinary(_pn_ + "ExpectedKeyFirst", getExpectedKeyFirst());
        _s_.appendBinary(_pn_ + "ExpectedKeyLast", getExpectedKeyLast());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ExclusiveStartKey", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "ProposeLimit", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Desc", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Prefix", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "VerifyBucketMeta", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "ExpectedKeyFirst", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "ExpectedKeyLast", "binary", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 2689376469133093665L;

    private Zeze.Net.Binary _ExclusiveStartKey;
    private int _ProposeLimit;
    private boolean _Desc;
    private Zeze.Net.Binary _Prefix;
    private boolean _VerifyBucketMeta;
    private Zeze.Net.Binary _ExpectedKeyFirst;
    private Zeze.Net.Binary _ExpectedKeyLast;

    public Zeze.Net.Binary getExclusiveStartKey() {
        return _ExclusiveStartKey;
    }

    public void setExclusiveStartKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ExclusiveStartKey = _v_;
    }

    public int getProposeLimit() {
        return _ProposeLimit;
    }

    public void setProposeLimit(int _v_) {
        _ProposeLimit = _v_;
    }

    public boolean isDesc() {
        return _Desc;
    }

    public void setDesc(boolean _v_) {
        _Desc = _v_;
    }

    public Zeze.Net.Binary getPrefix() {
        return _Prefix;
    }

    public void setPrefix(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Prefix = _v_;
    }

    public boolean isVerifyBucketMeta() {
        return _VerifyBucketMeta;
    }

    public void setVerifyBucketMeta(boolean _v_) {
        _VerifyBucketMeta = _v_;
    }

    public Zeze.Net.Binary getExpectedKeyFirst() {
        return _ExpectedKeyFirst;
    }

    public void setExpectedKeyFirst(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ExpectedKeyFirst = _v_;
    }

    public Zeze.Net.Binary getExpectedKeyLast() {
        return _ExpectedKeyLast;
    }

    public void setExpectedKeyLast(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _ExpectedKeyLast = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _ExclusiveStartKey = Zeze.Net.Binary.Empty;
        _Prefix = Zeze.Net.Binary.Empty;
        _ExpectedKeyFirst = Zeze.Net.Binary.Empty;
        _ExpectedKeyLast = Zeze.Net.Binary.Empty;
    }

    @SuppressWarnings("deprecation")
    public Data(Zeze.Net.@Nullable Binary _ExclusiveStartKey_, int _ProposeLimit_, boolean _Desc_, Zeze.Net.@Nullable Binary _Prefix_, boolean _VerifyBucketMeta_, Zeze.Net.@Nullable Binary _ExpectedKeyFirst_, Zeze.Net.@Nullable Binary _ExpectedKeyLast_) {
        if (_ExclusiveStartKey_ == null)
            _ExclusiveStartKey_ = Zeze.Net.Binary.Empty;
        _ExclusiveStartKey = _ExclusiveStartKey_;
        _ProposeLimit = _ProposeLimit_;
        _Desc = _Desc_;
        if (_Prefix_ == null)
            _Prefix_ = Zeze.Net.Binary.Empty;
        _Prefix = _Prefix_;
        _VerifyBucketMeta = _VerifyBucketMeta_;
        if (_ExpectedKeyFirst_ == null)
            _ExpectedKeyFirst_ = Zeze.Net.Binary.Empty;
        _ExpectedKeyFirst = _ExpectedKeyFirst_;
        if (_ExpectedKeyLast_ == null)
            _ExpectedKeyLast_ = Zeze.Net.Binary.Empty;
        _ExpectedKeyLast = _ExpectedKeyLast_;
    }

    @Override
    public void reset() {
        _ExclusiveStartKey = Zeze.Net.Binary.Empty;
        _ProposeLimit = 0;
        _Desc = false;
        _Prefix = Zeze.Net.Binary.Empty;
        _VerifyBucketMeta = false;
        _ExpectedKeyFirst = Zeze.Net.Binary.Empty;
        _ExpectedKeyLast = Zeze.Net.Binary.Empty;
    }

    @Override
    public Zeze.Builtin.Dbh2.BWalk toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BWalk();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BWalk)_o_);
    }

    public void assign(BWalk _o_) {
        _ExclusiveStartKey = _o_.getExclusiveStartKey();
        _ProposeLimit = _o_.getProposeLimit();
        _Desc = _o_.isDesc();
        _Prefix = _o_.getPrefix();
        _VerifyBucketMeta = _o_.isVerifyBucketMeta();
        _ExpectedKeyFirst = _o_.getExpectedKeyFirst();
        _ExpectedKeyLast = _o_.getExpectedKeyLast();
    }

    public void assign(BWalk.Data _o_) {
        _ExclusiveStartKey = _o_._ExclusiveStartKey;
        _ProposeLimit = _o_._ProposeLimit;
        _Desc = _o_._Desc;
        _Prefix = _o_._Prefix;
        _VerifyBucketMeta = _o_._VerifyBucketMeta;
        _ExpectedKeyFirst = _o_._ExpectedKeyFirst;
        _ExpectedKeyLast = _o_._ExpectedKeyLast;
    }

    @Override
    public BWalk.Data copy() {
        var _c_ = new BWalk.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BWalk.Data _a_, BWalk.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BWalk.Data clone() {
        return (BWalk.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.BWalk: {\n");
        _s_.append(_i1_).append("ExclusiveStartKey=").append(_ExclusiveStartKey).append(",\n");
        _s_.append(_i1_).append("ProposeLimit=").append(_ProposeLimit).append(",\n");
        _s_.append(_i1_).append("Desc=").append(_Desc).append(",\n");
        _s_.append(_i1_).append("Prefix=").append(_Prefix).append(",\n");
        _s_.append(_i1_).append("VerifyBucketMeta=").append(_VerifyBucketMeta).append(",\n");
        _s_.append(_i1_).append("ExpectedKeyFirst=").append(_ExpectedKeyFirst).append(",\n");
        _s_.append(_i1_).append("ExpectedKeyLast=").append(_ExpectedKeyLast).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return ByteBuffer.addPreAllocSize(_PRE_ALLOC_SIZE_, (long)_ExclusiveStartKey.size() + _Prefix.size() + _ExpectedKeyFirst.size() + _ExpectedKeyLast.size());
    }

    @Override
    public void preAllocSize(int _s_) {
        long _k_ = (long)_ExclusiveStartKey.size() + _Prefix.size() + _ExpectedKeyFirst.size() + _ExpectedKeyLast.size();
        _PRE_ALLOC_SIZE_ = ByteBuffer.updatePreAllocSize(_PRE_ALLOC_SIZE_, (int)Math.max(_s_ - _k_, 0L));
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            var _x_ = _ExclusiveStartKey;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            int _x_ = _ProposeLimit;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            boolean _x_ = _Desc;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _Prefix;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            boolean _x_ = _VerifyBucketMeta;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _ExpectedKeyFirst;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            var _x_ = _ExpectedKeyLast;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _ExclusiveStartKey = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ExclusiveStartKey = Zeze.Net.Binary.Empty;
        if (_i_ == 2) {
            _ProposeLimit = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ProposeLimit = 0;
        if (_i_ == 3) {
            _Desc = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Desc = false;
        if (_i_ == 4) {
            _Prefix = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Prefix = Zeze.Net.Binary.Empty;
        if (_i_ == 5) {
            _VerifyBucketMeta = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _VerifyBucketMeta = false;
        if (_i_ == 6) {
            _ExpectedKeyFirst = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ExpectedKeyFirst = Zeze.Net.Binary.Empty;
        if (_i_ == 7) {
            _ExpectedKeyLast = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ExpectedKeyLast = Zeze.Net.Binary.Empty;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BWalk.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BWalk.Data)_o_;
        if (!_ExclusiveStartKey.equals(_b_._ExclusiveStartKey))
            return false;
        if (_ProposeLimit != _b_._ProposeLimit)
            return false;
        if (_Desc != _b_._Desc)
            return false;
        if (!_Prefix.equals(_b_._Prefix))
            return false;
        if (_VerifyBucketMeta != _b_._VerifyBucketMeta)
            return false;
        if (!_ExpectedKeyFirst.equals(_b_._ExpectedKeyFirst))
            return false;
        if (!_ExpectedKeyLast.equals(_b_._ExpectedKeyLast))
            return false;
        return true;
    }
}
}
