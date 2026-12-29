// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BImportBatch extends Zeze.Transaction.Bean implements BImportBatchReadOnly {
    public static final long TYPEID = -5646365070941422863L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BImportBatch.class, TYPEID, BImportBatch::new).data(Data.class, Data::new)
            .field(1, "MigrationId", "long")
            .field(2, "SourceTerm", "long")
            .map(3, "Puts", "binary", "binary")
            .set(4, "Deletes", "binary")
            .build();

    private long _MigrationId;
    private long _SourceTerm;
    private final Zeze.Transaction.Collections.PMap1<Zeze.Net.Binary, Zeze.Net.Binary> _Puts;
    private static final Zeze.Transaction.Collections.Map1Meta<Zeze.Net.Binary, Zeze.Net.Binary> meta2_Puts
            = Zeze.Transaction.Collections.Map1Meta.get(Zeze.Net.Binary.class, Zeze.Net.Binary.class);

    private final Zeze.Transaction.Collections.PSet1<Zeze.Net.Binary> _Deletes;
    private static final Zeze.Transaction.Collections.Set1Meta<Zeze.Net.Binary> meta1_Deletes
            = Zeze.Transaction.Collections.Set1Meta.get(Zeze.Net.Binary.class);

    private static final java.lang.invoke.VarHandle vh_MigrationId;
    private static final java.lang.invoke.VarHandle vh_SourceTerm;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_MigrationId = _l_.findVarHandle(BImportBatch.class, "_MigrationId", long.class);
            vh_SourceTerm = _l_.findVarHandle(BImportBatch.class, "_SourceTerm", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getMigrationId() {
        if (!isManaged())
            return _MigrationId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _MigrationId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _MigrationId;
    }

    public void setMigrationId(long _v_) {
        if (!isManaged()) {
            _MigrationId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_MigrationId, _v_));
    }

    @Override
    public long getSourceTerm() {
        if (!isManaged())
            return _SourceTerm;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceTerm;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _SourceTerm;
    }

    public void setSourceTerm(long _v_) {
        if (!isManaged()) {
            _SourceTerm = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_SourceTerm, _v_));
    }

    public Zeze.Transaction.Collections.PMap1<Zeze.Net.Binary, Zeze.Net.Binary> getPuts() {
        return _Puts;
    }

    @Override
    public Zeze.Transaction.Collections.PMap1ReadOnly<Zeze.Net.Binary, Zeze.Net.Binary> getPutsReadOnly() {
        return new Zeze.Transaction.Collections.PMap1ReadOnly<>(_Puts);
    }

    public Zeze.Transaction.Collections.PSet1<Zeze.Net.Binary> getDeletes() {
        return _Deletes;
    }

    @Override
    public Zeze.Transaction.Collections.PSet1ReadOnly<Zeze.Net.Binary> getDeletesReadOnly() {
        return new Zeze.Transaction.Collections.PSet1ReadOnly<>(_Deletes);
    }

    public BImportBatch() {
        _Puts = new Zeze.Transaction.Collections.PMap1<>(3, meta2_Puts);
        _Deletes = new Zeze.Transaction.Collections.PSet1<>(4, meta1_Deletes);
    }

    public BImportBatch(long _MigrationId_, long _SourceTerm_) {
        _MigrationId = _MigrationId_;
        _SourceTerm = _SourceTerm_;
        _Puts = new Zeze.Transaction.Collections.PMap1<>(3, meta2_Puts);
        _Deletes = new Zeze.Transaction.Collections.PSet1<>(4, meta1_Deletes);
    }

    @Override
    public void reset() {
        setMigrationId(0);
        setSourceTerm(0);
        _Puts.clear();
        _Deletes.clear();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BImportBatch.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BImportBatch.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BImportBatch.Data)_o_);
    }

    public void assign(BImportBatch.Data _o_) {
        setMigrationId(_o_._MigrationId);
        setSourceTerm(_o_._SourceTerm);
        _Puts.assignData(_o_._Puts);
        _Deletes.assignData(_o_._Deletes);
        _unknown_ = null;
    }

    public void assign(BImportBatch _o_) {
        if (_o_ == this)
            return;
        setMigrationId(_o_.getMigrationId());
        setSourceTerm(_o_.getSourceTerm());
        _Puts.assign(_o_._Puts);
        _Deletes.assign(_o_._Deletes);
        _unknown_ = _o_._unknown_;
    }

    public BImportBatch copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BImportBatch copy() {
        var _c_ = new BImportBatch();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BImportBatch _a_, BImportBatch _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.BImportBatch: {\n");
        _s_.append(_i1_).append("MigrationId=").append(getMigrationId()).append(",\n");
        _s_.append(_i1_).append("SourceTerm=").append(getSourceTerm()).append(",\n");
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
        _s_.append(_i1_).append("Deletes={");
        if (!_Deletes.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Deletes) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Deletes.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("}\n");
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
            long _x_ = getMigrationId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSourceTerm();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = _Puts.getMap();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.MAP);
                _o_.WriteMapType(_n_, ByteBuffer.BYTES, ByteBuffer.BYTES);
                _x_.forEach((_k_, _v_) -> {
                    _o_.WriteBinary(_k_);
                    _o_.WriteBinary(_v_);
                });
            }
        }
        {
            var _x_ = _Deletes.getSet();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                _x_.forEach(_v_ -> {
                    _o_.WriteBinary(_v_);
                });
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
            setMigrationId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMigrationId(0);
        if (_i_ == 2) {
            setSourceTerm(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceTerm(0);
        if (_i_ == 3) {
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
        if (_i_ == 4) {
            var _x_ = _Deletes;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBinary(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Deletes.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BImportBatch))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BImportBatch)_o_;
        if (getMigrationId() != _b_.getMigrationId())
            return false;
        if (getSourceTerm() != _b_.getSourceTerm())
            return false;
        if (!_Puts.equals(_b_._Puts))
            return false;
        if (!_Deletes.equals(_b_._Deletes))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Puts.initRootInfo(_r_, this);
        _Deletes.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Puts.initRootInfoWithRedo(_r_, this);
        _Deletes.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getMigrationId() < 0)
            return true;
        if (getSourceTerm() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _MigrationId = _o_.ReadLong(_t_); return true;
        case 2: _SourceTerm = _o_.ReadLong(_t_); return true;
        case 3: _Puts.applyDelta(_t_, _o_); return true;
        case 4: _Deletes.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setMigrationId(_r_.getLong(_pn_ + "MigrationId"));
        setSourceTerm(_r_.getLong(_pn_ + "SourceTerm"));
        Zeze.Serialize.Helper.decodeJsonMap(this, "Puts", _Puts, _r_.getString(_pn_ + "Puts"));
        Zeze.Serialize.Helper.decodeJsonSet(_Deletes, Zeze.Net.Binary.class, _r_.getString(_pn_ + "Deletes"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "MigrationId", getMigrationId());
        _s_.appendLong(_pn_ + "SourceTerm", getSourceTerm());
        _s_.appendString(_pn_ + "Puts", Zeze.Serialize.Helper.encodeJson(_Puts));
        _s_.appendString(_pn_ + "Deletes", Zeze.Serialize.Helper.encodeJson(_Deletes));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "MigrationId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "SourceTerm", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Puts", "map", "binary", "binary"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Deletes", "set", "", "binary"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -5646365070941422863L;

    private long _MigrationId;
    private long _SourceTerm;
    private java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _Puts;
    private java.util.HashSet<Zeze.Net.Binary> _Deletes;

    public long getMigrationId() {
        return _MigrationId;
    }

    public void setMigrationId(long _v_) {
        _MigrationId = _v_;
    }

    public long getSourceTerm() {
        return _SourceTerm;
    }

    public void setSourceTerm(long _v_) {
        _SourceTerm = _v_;
    }

    public java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> getPuts() {
        return _Puts;
    }

    public void setPuts(java.util.HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Puts = _v_;
    }

    public java.util.HashSet<Zeze.Net.Binary> getDeletes() {
        return _Deletes;
    }

    public void setDeletes(java.util.HashSet<Zeze.Net.Binary> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Deletes = _v_;
    }

    public Data() {
        _Puts = new java.util.HashMap<>();
        _Deletes = new java.util.HashSet<>();
    }

    public Data(long _MigrationId_, long _SourceTerm_, java.util.@Nullable HashMap<Zeze.Net.Binary, Zeze.Net.Binary> _Puts_, java.util.@Nullable HashSet<Zeze.Net.Binary> _Deletes_) {
        _MigrationId = _MigrationId_;
        _SourceTerm = _SourceTerm_;
        if (_Puts_ == null)
            _Puts_ = new java.util.HashMap<>();
        _Puts = _Puts_;
        if (_Deletes_ == null)
            _Deletes_ = new java.util.HashSet<>();
        _Deletes = _Deletes_;
    }

    @Override
    public void reset() {
        _MigrationId = 0;
        _SourceTerm = 0;
        _Puts.clear();
        _Deletes.clear();
    }

    @Override
    public Zeze.Builtin.Dbh2.BImportBatch toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BImportBatch();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BImportBatch)_o_);
    }

    public void assign(BImportBatch _o_) {
        _MigrationId = _o_.getMigrationId();
        _SourceTerm = _o_.getSourceTerm();
        _Puts.clear();
        _o_._Puts.forEach(_Puts::put);
        _Deletes.clear();
        _o_._Deletes.forEach(_Deletes::add);
    }

    public void assign(BImportBatch.Data _o_) {
        if (_o_ == this)
            return;
        _MigrationId = _o_._MigrationId;
        _SourceTerm = _o_._SourceTerm;
        _Puts.clear();
        _Puts.putAll(_o_._Puts);
        _Deletes.clear();
        _Deletes.addAll(_o_._Deletes);
    }

    @Override
    public BImportBatch.Data copy() {
        var _c_ = new BImportBatch.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BImportBatch.Data _a_, BImportBatch.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BImportBatch.Data clone() {
        return (BImportBatch.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.BImportBatch: {\n");
        _s_.append(_i1_).append("MigrationId=").append(_MigrationId).append(",\n");
        _s_.append(_i1_).append("SourceTerm=").append(_SourceTerm).append(",\n");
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
        _s_.append(_i1_).append("Deletes={");
        if (!_Deletes.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Deletes) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Deletes.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("}\n");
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
            long _x_ = _MigrationId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = _SourceTerm;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            var _x_ = _Puts;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.MAP);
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
            var _x_ = _Deletes;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                for (var _v_ : _x_) {
                    _o_.WriteBinary(_v_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _MigrationId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _MigrationId = 0;
        if (_i_ == 2) {
            _SourceTerm = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceTerm = 0;
        if (_i_ == 3) {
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
        if (_i_ == 4) {
            var _x_ = _Deletes;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBinary(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Deletes.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BImportBatch.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BImportBatch.Data)_o_;
        if (_MigrationId != _b_._MigrationId)
            return false;
        if (_SourceTerm != _b_._SourceTerm)
            return false;
        if (!_Puts.equals(_b_._Puts))
            return false;
        if (!_Deletes.equals(_b_._Deletes))
            return false;
        return true;
    }
}
}
