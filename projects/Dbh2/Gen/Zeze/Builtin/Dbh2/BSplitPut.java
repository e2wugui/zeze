// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BSplitPut extends Zeze.Transaction.Bean implements BSplitPutReadOnly {
    public static final long TYPEID = 5420980520394401381L;

    private boolean _fromTransaction;
    private final Zeze.Transaction.Collections.PMap1<Zeze.Net.Binary, Zeze.Net.Binary> _Puts; // 包含delete，用Binary.Empty表示。
    private static final Zeze.Transaction.Collections.Map1Meta<Zeze.Net.Binary, Zeze.Net.Binary> meta2_Puts
            = Zeze.Transaction.Collections.Map1Meta.get(Zeze.Net.Binary.class, Zeze.Net.Binary.class);

    private long _SourceTerm;

    private static final java.lang.invoke.VarHandle vh_fromTransaction;
    private static final java.lang.invoke.VarHandle vh_SourceTerm;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_fromTransaction = _l_.findVarHandle(BSplitPut.class, "_fromTransaction", boolean.class);
            vh_SourceTerm = _l_.findVarHandle(BSplitPut.class, "_SourceTerm", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public boolean isFromTransaction() {
        if (!isManaged())
            return _fromTransaction;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _fromTransaction;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _fromTransaction;
    }

    public void setFromTransaction(boolean _v_) {
        if (!isManaged()) {
            _fromTransaction = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 1, vh_fromTransaction, _v_));
    }

    public Zeze.Transaction.Collections.PMap1<Zeze.Net.Binary, Zeze.Net.Binary> getPuts() {
        return _Puts;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Zeze.Net.Binary, Zeze.Net.Binary> getPutsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_Puts);
    }

    @Override
    public long getSourceTerm() {
        if (!isManaged())
            return _SourceTerm;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceTerm;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _SourceTerm;
    }

    public void setSourceTerm(long _v_) {
        if (!isManaged()) {
            _SourceTerm = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_SourceTerm, _v_));
    }

    @SuppressWarnings("deprecation")
    public BSplitPut() {
        _Puts = new Zeze.Transaction.Collections.PMap1<>(meta2_Puts);
        _Puts.variableId(2);
    }

    @SuppressWarnings("deprecation")
    public BSplitPut(boolean _fromTransaction_, long _SourceTerm_) {
        _fromTransaction = _fromTransaction_;
        _Puts = new Zeze.Transaction.Collections.PMap1<>(meta2_Puts);
        _Puts.variableId(2);
        _SourceTerm = _SourceTerm_;
    }

    @Override
    public void reset() {
        setFromTransaction(false);
        _Puts.clear();
        setSourceTerm(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BSplitPut.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BSplitPut.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BSplitPut.Data)_o_);
    }

    public void assign(BSplitPut.Data _o_) {
        setFromTransaction(_o_._fromTransaction);
        _Puts.assignData(_o_._Puts);
        setSourceTerm(_o_._SourceTerm);
        _unknown_ = null;
    }

    public void assign(BSplitPut _o_) {
        if (_o_ == this)
            return;
        setFromTransaction(_o_.isFromTransaction());
        _Puts.assign(_o_._Puts);
        setSourceTerm(_o_.getSourceTerm());
        _unknown_ = _o_._unknown_;
    }

    public BSplitPut copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BSplitPut copy() {
        var _c_ = new BSplitPut();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BSplitPut _a_, BSplitPut _b_) {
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
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("Zeze.Builtin.Dbh2.BSplitPut: {\n");
        _s_.append(_i1_).append("fromTransaction=").append(isFromTransaction()).append(",\n");
        _s_.append(_i1_).append("Puts={");
        if (!_Puts.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Puts.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Puts.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("SourceTerm=").append(getSourceTerm()).append('\n');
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
            boolean _x_ = isFromTransaction();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _Puts.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BYTES, ByteBuffer.BYTES);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteBinary(_k_);
                    _o_.WriteBinary(_v_);
                });
            }
        }
        {
            long _x_ = getSourceTerm();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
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
            setFromTransaction(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setFromTransaction(false);
        if (_i_ == 2) {
            var _x_ = _Puts;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadBinary(_s_);
                    var _v_ = _o_.ReadBinary(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Puts.clear();
        if (_i_ == 3) {
            setSourceTerm(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceTerm(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSplitPut))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSplitPut)_o_;
        if (isFromTransaction() != _b_.isFromTransaction())
            return false;
        if (!_Puts.equals(_b_._Puts))
            return false;
        if (getSourceTerm() != _b_.getSourceTerm())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Puts.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Puts.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getSourceTerm() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _fromTransaction = _o_.ReadBool(_t_); return true;
        case 2: _Puts.applyDelta(_t_, _o_); return true;
        case 3: _SourceTerm = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        setFromTransaction(_r_.getBoolean(_pn_ + "fromTransaction"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Puts", _Puts, _r_.getString(_pn_ + "Puts"));
        setSourceTerm(_r_.getLong(_pn_ + "SourceTerm"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendBoolean(_pn_ + "fromTransaction", isFromTransaction());
        _s_.appendString(_pn_ + "Puts", Zeze.Serialize.Helper.encodeJson(_Puts));
        _s_.appendLong(_pn_ + "SourceTerm", getSourceTerm());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "fromTransaction", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Puts", "map", "binary", "binary"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SourceTerm", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 5420980520394401381L;

    private boolean _fromTransaction;
    private java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _Puts; // 包含delete，用Binary.Empty表示。
    private long _SourceTerm;

    public boolean isFromTransaction() {
        return _fromTransaction;
    }

    public void setFromTransaction(boolean _v_) {
        _fromTransaction = _v_;
    }

    public java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> getPuts() {
        return _Puts;
    }

    public void setPuts(java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Puts = _v_;
    }

    public long getSourceTerm() {
        return _SourceTerm;
    }

    public void setSourceTerm(long _v_) {
        _SourceTerm = _v_;
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _Puts = new java.util.HashMap<>();
    }

    @SuppressWarnings("deprecation")
    public Data(boolean _fromTransaction_, java.util.@Nullable HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _Puts_, long _SourceTerm_) {
        _fromTransaction = _fromTransaction_;
        if (_Puts_ == null)
            _Puts_ = new java.util.HashMap<>();
        _Puts = _Puts_;
        _SourceTerm = _SourceTerm_;
    }

    @Override
    public void reset() {
        _fromTransaction = false;
        _Puts.clear();
        _SourceTerm = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.BSplitPut toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BSplitPut();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BSplitPut)_o_);
    }

    public void assign(BSplitPut _o_) {
        _fromTransaction = _o_.isFromTransaction();
        _Puts.clear();
        _o_._Puts.forEach(_Puts::put);
        _SourceTerm = _o_.getSourceTerm();
    }

    public void assign(BSplitPut.Data _o_) {
        if (_o_ == this)
            return;
        _fromTransaction = _o_._fromTransaction;
        _Puts.clear();
        _Puts.putAll(_o_._Puts);
        _SourceTerm = _o_._SourceTerm;
    }

    @Override
    public BSplitPut.Data copy() {
        var _c_ = new BSplitPut.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BSplitPut.Data _a_, BSplitPut.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BSplitPut.Data clone() {
        return (BSplitPut.Data)super.clone();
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
        var _i2_ = Zeze.Util.Str.indent(_l_ + 8);
        _s_.append("Zeze.Builtin.Dbh2.BSplitPut: {\n");
        _s_.append(_i1_).append("fromTransaction=").append(_fromTransaction).append(",\n");
        _s_.append(_i1_).append("Puts={");
        if (!_Puts.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _e_ : _Puts.entrySet()) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Puts.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Key=").append(_e_.getKey()).append(",\n");
                _s_.append(_i2_).append("Value=").append(_e_.getValue()).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("},\n");
        _s_.append(_i1_).append("SourceTerm=").append(_SourceTerm).append('\n');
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
            boolean _x_ = _fromTransaction;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _Puts;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BYTES, ByteBuffer.BYTES);
                for (var _e_ : _x_.entrySet()) {
                    _o_.WriteBinary(_e_.getKey());
                    _o_.WriteBinary(_e_.getValue());
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            long _x_ = _SourceTerm;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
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
            _fromTransaction = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _fromTransaction = false;
        if (_i_ == 2) {
            var _x_ = _Puts;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.MAP) {
                int _s_ = (_t_ = _o_.ReadByte()) >> ByteBuffer.TAG_SHIFT;
                for (int _n_ = _o_.ReadUIntPositive(); _n_ > 0; _n_--) {
                    var _k_ = _o_.ReadBinary(_s_);
                    var _v_ = _o_.ReadBinary(_t_);
                    _x_.put(_k_, _v_);
                }
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Map");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Puts.clear();
        if (_i_ == 3) {
            _SourceTerm = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceTerm = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BSplitPut.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BSplitPut.Data)_o_;
        if (_fromTransaction != _b_._fromTransaction)
            return false;
        if (!_Puts.equals(_b_._Puts))
            return false;
        if (_SourceTerm != _b_._SourceTerm)
            return false;
        return true;
    }
}
}
