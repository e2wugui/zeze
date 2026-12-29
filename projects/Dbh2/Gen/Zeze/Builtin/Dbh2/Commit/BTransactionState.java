// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BTransactionState extends Zeze.Transaction.Bean implements BTransactionStateReadOnly {
    public static final long TYPEID = 7092279656883376454L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BTransactionState.class, TYPEID, BTransactionState::new).data(Data.class, Data::new)
            .field(1, "State", "int")
            .list(2, "Buckets", "string")
            .list(3, "FenceBuckets", "string")
            .field(4, "Master", "string")
            .list(5, "BucketIdentities", BCommitBucket.class)
            .build();

    private int _State;
    private final Zeze.Transaction.Collections.PList1<String> _Buckets;
    private static final Zeze.Transaction.Collections.List1Meta<String> meta1_Buckets
            = Zeze.Transaction.Collections.List1Meta.get(String.class);

    private final Zeze.Transaction.Collections.PList1<String> _FenceBuckets;
    private static final Zeze.Transaction.Collections.List1Meta<String> meta1_FenceBuckets
            = Zeze.Transaction.Collections.List1Meta.get(String.class);

    private String _Master;
    private final Zeze.Transaction.Collections.PList2<Zeze.Builtin.Dbh2.Commit.BCommitBucket> _BucketIdentities;
    private static final Zeze.Transaction.Collections.List2Meta<Zeze.Builtin.Dbh2.Commit.BCommitBucket> meta1_BucketIdentities
            = Zeze.Transaction.Collections.List2Meta.get(Zeze.Builtin.Dbh2.Commit.BCommitBucket.class);

    private static final java.lang.invoke.VarHandle vh_State;
    private static final java.lang.invoke.VarHandle vh_Master;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_State = _l_.findVarHandle(BTransactionState.class, "_State", int.class);
            vh_Master = _l_.findVarHandle(BTransactionState.class, "_Master", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getState() {
        if (!isManaged())
            return _State;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _State;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _State;
    }

    public void setState(int _v_) {
        if (!isManaged()) {
            _State = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_State, _v_));
    }

    public Zeze.Transaction.Collections.PList1<String> getBuckets() {
        return _Buckets;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<String> getBucketsReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_Buckets);
    }

    public Zeze.Transaction.Collections.PList1<String> getFenceBuckets() {
        return _FenceBuckets;
    }

    @Override
    public Zeze.Transaction.Collections.PList1ReadOnly<String> getFenceBucketsReadOnly() {
        return new Zeze.Transaction.Collections.PList1ReadOnly<>(_FenceBuckets);
    }

    @Override
    public String getMaster() {
        if (!isManaged())
            return _Master;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Master;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 4);
        return log != null ? log.stringValue() : _Master;
    }

    public void setMaster(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Master = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 4, vh_Master, _v_));
    }

    public Zeze.Transaction.Collections.PList2<Zeze.Builtin.Dbh2.Commit.BCommitBucket> getBucketIdentities() {
        return _BucketIdentities;
    }

    @Override
    public Zeze.Transaction.Collections.PList2ReadOnly<Zeze.Builtin.Dbh2.Commit.BCommitBucket, Zeze.Builtin.Dbh2.Commit.BCommitBucketReadOnly> getBucketIdentitiesReadOnly() {
        return new Zeze.Transaction.Collections.PList2ReadOnly<>(_BucketIdentities);
    }

    public BTransactionState() {
        _Buckets = new Zeze.Transaction.Collections.PList1<>(2, meta1_Buckets);
        _FenceBuckets = new Zeze.Transaction.Collections.PList1<>(3, meta1_FenceBuckets);
        _Master = "";
        _BucketIdentities = new Zeze.Transaction.Collections.PList2<>(5, meta1_BucketIdentities);
    }

    public BTransactionState(int _State_, @Nullable String _Master_) {
        _State = _State_;
        _Buckets = new Zeze.Transaction.Collections.PList1<>(2, meta1_Buckets);
        _FenceBuckets = new Zeze.Transaction.Collections.PList1<>(3, meta1_FenceBuckets);
        if (_Master_ == null)
            _Master_ = "";
        _Master = _Master_;
        _BucketIdentities = new Zeze.Transaction.Collections.PList2<>(5, meta1_BucketIdentities);
    }

    @Override
    public void reset() {
        setState(0);
        _Buckets.clear();
        _FenceBuckets.clear();
        setMaster("");
        _BucketIdentities.clear();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BTransactionState.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Commit.BTransactionState.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Commit.BTransactionState.Data)_o_);
    }

    public void assign(BTransactionState.Data _o_) {
        setState(_o_._State);
        _Buckets.assignData(_o_._Buckets);
        _FenceBuckets.assignData(_o_._FenceBuckets);
        setMaster(_o_._Master);
        _BucketIdentities.assignData(_o_._BucketIdentities);
        _unknown_ = null;
    }

    public void assign(BTransactionState _o_) {
        if (_o_ == this)
            return;
        setState(_o_.getState());
        _Buckets.assign(_o_._Buckets);
        _FenceBuckets.assign(_o_._FenceBuckets);
        setMaster(_o_.getMaster());
        _BucketIdentities.assign(_o_._BucketIdentities);
        _unknown_ = _o_._unknown_;
    }

    public BTransactionState copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BTransactionState copy() {
        var _c_ = new BTransactionState();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BTransactionState _a_, BTransactionState _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BTransactionState: {\n");
        _s_.append(_i1_).append("State=").append(getState()).append(",\n");
        _s_.append(_i1_).append("Buckets=[");
        if (!_Buckets.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Buckets) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Buckets.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("FenceBuckets=[");
        if (!_FenceBuckets.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _FenceBuckets) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_FenceBuckets.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("Master=").append(getMaster()).append(",\n");
        _s_.append(_i1_).append("BucketIdentities=[");
        if (!_BucketIdentities.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _BucketIdentities) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_BucketIdentities.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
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
            int _x_ = getState();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _Buckets.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                Zeze.Collections.Persistents.forEach(_x_, _o_, ByteBuffer::WriteString);
            }
        }
        {
            var _x_ = _FenceBuckets.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                Zeze.Collections.Persistents.forEach(_x_, _o_, ByteBuffer::WriteString);
            }
        }
        {
            String _x_ = getMaster();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _BucketIdentities.getList();
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                Zeze.Collections.Persistents.encodeList(_x_, _o_);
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
            setState(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setState(0);
        if (_i_ == 2) {
            var _x_ = _Buckets;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Buckets.clear();
        if (_i_ == 3) {
            var _x_ = _FenceBuckets;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _FenceBuckets.clear();
        if (_i_ == 4) {
            setMaster(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMaster("");
        if (_i_ == 5) {
            var _x_ = _BucketIdentities;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new Zeze.Builtin.Dbh2.Commit.BCommitBucket(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _BucketIdentities.clear();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BTransactionState))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BTransactionState)_o_;
        if (getState() != _b_.getState())
            return false;
        if (!_Buckets.equals(_b_._Buckets))
            return false;
        if (!_FenceBuckets.equals(_b_._FenceBuckets))
            return false;
        if (!getMaster().equals(_b_.getMaster()))
            return false;
        if (!_BucketIdentities.equals(_b_._BucketIdentities))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Buckets.initRootInfo(_r_, this);
        _FenceBuckets.initRootInfo(_r_, this);
        _BucketIdentities.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Buckets.initRootInfoWithRedo(_r_, this);
        _FenceBuckets.initRootInfoWithRedo(_r_, this);
        _BucketIdentities.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getState() < 0)
            return true;
        for (var _v_ : _BucketIdentities) {
            if (_v_.negativeCheck())
                return true;
        }
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _State = _o_.ReadInt(_t_); return true;
        case 2: _Buckets.applyDelta(_t_, _o_); return true;
        case 3: _FenceBuckets.applyDelta(_t_, _o_); return true;
        case 4: _Master = _o_.ReadString(_t_); return true;
        case 5: _BucketIdentities.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setState(_r_.getInt(_pn_ + "State"));
        Zeze.Serialize.Helper.decodeJsonList(_Buckets, String.class, _r_.getString(_pn_ + "Buckets"));
        Zeze.Serialize.Helper.decodeJsonList(_FenceBuckets, String.class, _r_.getString(_pn_ + "FenceBuckets"));
        setMaster(_r_.getString(_pn_ + "Master"));
        if (getMaster() == null)
            setMaster("");
        Zeze.Serialize.Helper.decodeJsonList(_BucketIdentities, Zeze.Builtin.Dbh2.Commit.BCommitBucket.class, _r_.getString(_pn_ + "BucketIdentities"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "State", getState());
        _s_.appendString(_pn_ + "Buckets", Zeze.Serialize.Helper.encodeJson(_Buckets));
        _s_.appendString(_pn_ + "FenceBuckets", Zeze.Serialize.Helper.encodeJson(_FenceBuckets));
        _s_.appendString(_pn_ + "Master", getMaster());
        _s_.appendString(_pn_ + "BucketIdentities", Zeze.Serialize.Helper.encodeJson(_BucketIdentities));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "State", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Buckets", "list", "", "string"));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "FenceBuckets", "list", "", "string"));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "Master", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "BucketIdentities", "list", "", "Zeze.Builtin.Dbh2.Commit.BCommitBucket"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 7092279656883376454L;

    private int _State;
    private java.util.ArrayList<String> _Buckets;
    private java.util.ArrayList<String> _FenceBuckets;
    private String _Master;
    private java.util.ArrayList<Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data> _BucketIdentities;

    public int getState() {
        return _State;
    }

    public void setState(int _v_) {
        _State = _v_;
    }

    public java.util.ArrayList<String> getBuckets() {
        return _Buckets;
    }

    public void setBuckets(java.util.ArrayList<String> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Buckets = _v_;
    }

    public java.util.ArrayList<String> getFenceBuckets() {
        return _FenceBuckets;
    }

    public void setFenceBuckets(java.util.ArrayList<String> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _FenceBuckets = _v_;
    }

    public String getMaster() {
        return _Master;
    }

    public void setMaster(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Master = _v_;
    }

    public java.util.ArrayList<Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data> getBucketIdentities() {
        return _BucketIdentities;
    }

    public void setBucketIdentities(java.util.ArrayList<Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data> _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _BucketIdentities = _v_;
    }

    public Data() {
        _Buckets = new java.util.ArrayList<>();
        _FenceBuckets = new java.util.ArrayList<>();
        _Master = "";
        _BucketIdentities = new java.util.ArrayList<>();
    }

    public Data(int _State_, java.util.@Nullable ArrayList<String> _Buckets_, java.util.@Nullable ArrayList<String> _FenceBuckets_, @Nullable String _Master_, java.util.@Nullable ArrayList<Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data> _BucketIdentities_) {
        _State = _State_;
        if (_Buckets_ == null)
            _Buckets_ = new java.util.ArrayList<>();
        _Buckets = _Buckets_;
        if (_FenceBuckets_ == null)
            _FenceBuckets_ = new java.util.ArrayList<>();
        _FenceBuckets = _FenceBuckets_;
        if (_Master_ == null)
            _Master_ = "";
        _Master = _Master_;
        if (_BucketIdentities_ == null)
            _BucketIdentities_ = new java.util.ArrayList<>();
        _BucketIdentities = _BucketIdentities_;
    }

    @Override
    public void reset() {
        _State = 0;
        _Buckets.clear();
        _FenceBuckets.clear();
        _Master = "";
        _BucketIdentities.clear();
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BTransactionState toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Commit.BTransactionState();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BTransactionState)_o_);
    }

    public void assign(BTransactionState _o_) {
        _State = _o_.getState();
        _Buckets.clear();
        Zeze.Collections.Persistents.copyTo(_o_._Buckets.getList(), _Buckets);
        _FenceBuckets.clear();
        Zeze.Collections.Persistents.copyTo(_o_._FenceBuckets.getList(), _FenceBuckets);
        _Master = _o_.getMaster();
        _BucketIdentities.clear();
        _o_._BucketIdentities.toDataList(_BucketIdentities);
    }

    public void assign(BTransactionState.Data _o_) {
        if (_o_ == this)
            return;
        _State = _o_._State;
        _Buckets.clear();
        _Buckets.addAll(_o_._Buckets);
        _FenceBuckets.clear();
        _FenceBuckets.addAll(_o_._FenceBuckets);
        _Master = _o_._Master;
        _BucketIdentities.clear();
        _BucketIdentities.ensureCapacity(_o_._BucketIdentities.size());
        for (int _i_ = 0, _n_ = _o_._BucketIdentities.size(); _i_ < _n_; _i_++)
            _BucketIdentities.add(_o_._BucketIdentities.get(_i_).copy());
    }

    @Override
    public BTransactionState.Data copy() {
        var _c_ = new BTransactionState.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BTransactionState.Data _a_, BTransactionState.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BTransactionState.Data clone() {
        return (BTransactionState.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BTransactionState: {\n");
        _s_.append(_i1_).append("State=").append(_State).append(",\n");
        _s_.append(_i1_).append("Buckets=[");
        if (!_Buckets.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _Buckets) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_Buckets.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("FenceBuckets=[");
        if (!_FenceBuckets.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _FenceBuckets) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_FenceBuckets.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=").append(_v_).append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("],\n");
        _s_.append(_i1_).append("Master=").append(_Master).append(",\n");
        _s_.append(_i1_).append("BucketIdentities=[");
        if (!_BucketIdentities.isEmpty()) {
            _s_.append('\n');
            int _n_ = 0;
            for (var _v_ : _BucketIdentities) {
                if (++_n_ > 1000) {
                    _s_.append(_i2_).append("...[").append(_BucketIdentities.size()).append("]\n");
                    break;
                }
                _s_.append(_i2_).append("Item=");
                _v_.buildString(_s_, _l_ + 12);
                _s_.append(",\n");
            }
            _s_.append(_i1_);
        }
        _s_.append("]\n");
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
            int _x_ = _State;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            var _x_ = _Buckets;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _o_.WriteString(_v_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            var _x_ = _FenceBuckets;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BYTES);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _o_.WriteString(_v_);
                    _n_--;
                }
                if (_n_ != 0)
                    throw new java.util.ConcurrentModificationException(String.valueOf(_n_));
            }
        }
        {
            String _x_ = _Master;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _BucketIdentities;
            int _n_ = _x_.size();
            if (_n_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.LIST);
                _o_.WriteListType(_n_, ByteBuffer.BEAN);
                for (int _j_ = 0, _c_ = _x_.size(); _j_ < _c_; _j_++) {
                    var _v_ = _x_.get(_j_);
                    _v_.encode(_o_);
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
            _State = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _State = 0;
        if (_i_ == 2) {
            var _x_ = _Buckets;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Buckets.clear();
        if (_i_ == 3) {
            var _x_ = _FenceBuckets;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadString(_t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _FenceBuckets.clear();
        if (_i_ == 4) {
            _Master = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Master = "";
        if (_i_ == 5) {
            var _x_ = _BucketIdentities;
            _x_.clear();
            if ((_t_ & ByteBuffer.TAG_MASK) == ByteBuffer.LIST) {
                for (int _n_ = _o_.ReadTagSize(_t_ = _o_.ReadByte()); _n_ > 0; _n_--)
                    _x_.add(_o_.ReadBean(new Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data(), _t_));
            } else
                _o_.SkipUnknownFieldOrThrow(_t_, "Collection");
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _BucketIdentities.clear();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BTransactionState.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BTransactionState.Data)_o_;
        if (_State != _b_._State)
            return false;
        if (!_Buckets.equals(_b_._Buckets))
            return false;
        if (!_FenceBuckets.equals(_b_._FenceBuckets))
            return false;
        if (!_Master.equals(_b_._Master))
            return false;
        if (!_BucketIdentities.equals(_b_._BucketIdentities))
            return false;
        return true;
    }
}
}
