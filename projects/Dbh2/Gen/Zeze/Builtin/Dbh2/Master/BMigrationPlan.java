// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 桶迁移协议：Master 为唯一拓扑提交点，每桶至多一个在途迁移
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BMigrationPlan extends Zeze.Transaction.Bean implements BMigrationPlanReadOnly {
    public static final long TYPEID = 7616479249786104283L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BMigrationPlan.class, TYPEID, BMigrationPlan::new).data(Data.class, Data::new)
            .field(1, "MigrationId", "long")
            .field(2, "SourceBucketId", "long")
            .field(3, "SourceEpoch", "long")
            .field(4, "IsMove", "bool")
            .field(5, "SplitKey", "binary")
            .field(6, "TargetBucket", Zeze.Builtin.Dbh2.BBucketMeta.class)
            .field(7, "NewSourceEpoch", "long")
            .build();

    private long _MigrationId;
    private long _SourceBucketId;
    private long _SourceEpoch;
    private boolean _IsMove;
    private Zeze.Net.Binary _SplitKey;
    private final Zeze.Transaction.Collections.CollOne<Zeze.Builtin.Dbh2.BBucketMeta> _TargetBucket;
    private long _NewSourceEpoch;

    private static final java.lang.invoke.VarHandle vh_MigrationId;
    private static final java.lang.invoke.VarHandle vh_SourceBucketId;
    private static final java.lang.invoke.VarHandle vh_SourceEpoch;
    private static final java.lang.invoke.VarHandle vh_IsMove;
    private static final java.lang.invoke.VarHandle vh_SplitKey;
    private static final java.lang.invoke.VarHandle vh_NewSourceEpoch;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_MigrationId = _l_.findVarHandle(BMigrationPlan.class, "_MigrationId", long.class);
            vh_SourceBucketId = _l_.findVarHandle(BMigrationPlan.class, "_SourceBucketId", long.class);
            vh_SourceEpoch = _l_.findVarHandle(BMigrationPlan.class, "_SourceEpoch", long.class);
            vh_IsMove = _l_.findVarHandle(BMigrationPlan.class, "_IsMove", boolean.class);
            vh_SplitKey = _l_.findVarHandle(BMigrationPlan.class, "_SplitKey", Zeze.Net.Binary.class);
            vh_NewSourceEpoch = _l_.findVarHandle(BMigrationPlan.class, "_NewSourceEpoch", long.class);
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
    public long getSourceBucketId() {
        if (!isManaged())
            return _SourceBucketId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceBucketId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _SourceBucketId;
    }

    public void setSourceBucketId(long _v_) {
        if (!isManaged()) {
            _SourceBucketId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_SourceBucketId, _v_));
    }

    @Override
    public long getSourceEpoch() {
        if (!isManaged())
            return _SourceEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _SourceEpoch;
    }

    public void setSourceEpoch(long _v_) {
        if (!isManaged()) {
            _SourceEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_SourceEpoch, _v_));
    }

    @Override
    public boolean isIsMove() {
        if (!isManaged())
            return _IsMove;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _IsMove;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _IsMove;
    }

    public void setIsMove(boolean _v_) {
        if (!isManaged()) {
            _IsMove = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 4, vh_IsMove, _v_));
    }

    @Override
    public Zeze.Net.Binary getSplitKey() {
        if (!isManaged())
            return _SplitKey;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SplitKey;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _SplitKey;
    }

    public void setSplitKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _SplitKey = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 5, vh_SplitKey, _v_));
    }

    public Zeze.Builtin.Dbh2.BBucketMeta getTargetBucket() {
        return _TargetBucket.getValue();
    }

    public void setTargetBucket(Zeze.Builtin.Dbh2.BBucketMeta _v_) {
        _TargetBucket.setValue(_v_);
    }

    @Override
    public Zeze.Builtin.Dbh2.BBucketMetaReadOnly getTargetBucketReadOnly() {
        return _TargetBucket.getValue();
    }

    @Override
    public long getNewSourceEpoch() {
        if (!isManaged())
            return _NewSourceEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _NewSourceEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _NewSourceEpoch;
    }

    public void setNewSourceEpoch(long _v_) {
        if (!isManaged()) {
            _NewSourceEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 7, vh_NewSourceEpoch, _v_));
    }

    public BMigrationPlan() {
        _SplitKey = Zeze.Net.Binary.Empty;
        _TargetBucket = new Zeze.Transaction.Collections.CollOne<>(6, new Zeze.Builtin.Dbh2.BBucketMeta(), Zeze.Builtin.Dbh2.BBucketMeta::new);
    }

    public BMigrationPlan(long _MigrationId_, long _SourceBucketId_, long _SourceEpoch_, boolean _IsMove_, Zeze.Net.@Nullable Binary _SplitKey_, long _NewSourceEpoch_) {
        _MigrationId = _MigrationId_;
        _SourceBucketId = _SourceBucketId_;
        _SourceEpoch = _SourceEpoch_;
        _IsMove = _IsMove_;
        if (_SplitKey_ == null)
            _SplitKey_ = Zeze.Net.Binary.Empty;
        _SplitKey = _SplitKey_;
        _TargetBucket = new Zeze.Transaction.Collections.CollOne<>(6, new Zeze.Builtin.Dbh2.BBucketMeta(), Zeze.Builtin.Dbh2.BBucketMeta::new);
        _NewSourceEpoch = _NewSourceEpoch_;
    }

    @Override
    public void reset() {
        setMigrationId(0);
        setSourceBucketId(0);
        setSourceEpoch(0);
        setIsMove(false);
        setSplitKey(Zeze.Net.Binary.Empty);
        _TargetBucket.reset();
        setNewSourceEpoch(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data)_o_);
    }

    public void assign(BMigrationPlan.Data _o_) {
        setMigrationId(_o_._MigrationId);
        setSourceBucketId(_o_._SourceBucketId);
        setSourceEpoch(_o_._SourceEpoch);
        setIsMove(_o_._IsMove);
        setSplitKey(_o_._SplitKey);
        var _d__TargetBucket = new Zeze.Builtin.Dbh2.BBucketMeta();
        _d__TargetBucket.assign(_o_._TargetBucket);
        _TargetBucket.setValue(_d__TargetBucket);
        setNewSourceEpoch(_o_._NewSourceEpoch);
        _unknown_ = null;
    }

    public void assign(BMigrationPlan _o_) {
        if (_o_ == this)
            return;
        setMigrationId(_o_.getMigrationId());
        setSourceBucketId(_o_.getSourceBucketId());
        setSourceEpoch(_o_.getSourceEpoch());
        setIsMove(_o_.isIsMove());
        setSplitKey(_o_.getSplitKey());
        _TargetBucket.assign(_o_._TargetBucket);
        setNewSourceEpoch(_o_.getNewSourceEpoch());
        _unknown_ = _o_._unknown_;
    }

    private BMigrationPlan(BMigrationPlan _o_) {
        setMigrationId(_o_.getMigrationId());
        setSourceBucketId(_o_.getSourceBucketId());
        setSourceEpoch(_o_.getSourceEpoch());
        setIsMove(_o_.isIsMove());
        setSplitKey(_o_.getSplitKey());
        _TargetBucket = new Zeze.Transaction.Collections.CollOne<>(6, _o_._TargetBucket.getValue().copy(), Zeze.Builtin.Dbh2.BBucketMeta::new);
        setNewSourceEpoch(_o_.getNewSourceEpoch());
        _unknown_ = _o_._unknown_;
    }

    public BMigrationPlan copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BMigrationPlan copy() {
        return new BMigrationPlan(this);
    }

    public static void swap(BMigrationPlan _a_, BMigrationPlan _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationPlan: {\n");
        _s_.append(_i1_).append("MigrationId=").append(getMigrationId()).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(getSourceBucketId()).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(getSourceEpoch()).append(",\n");
        _s_.append(_i1_).append("IsMove=").append(isIsMove()).append(",\n");
        _s_.append(_i1_).append("SplitKey=").append(getSplitKey()).append(",\n");
        _s_.append(_i1_).append("TargetBucket=");
        _TargetBucket.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("NewSourceEpoch=").append(getNewSourceEpoch()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(getSplitKey().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, getSplitKey().size());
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
            long _x_ = getSourceBucketId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSourceEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = isIsMove();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = getSplitKey();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 6, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _TargetBucket.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            long _x_ = getNewSourceEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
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
            setMigrationId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMigrationId(0);
        if (_i_ == 2) {
            setSourceBucketId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceBucketId(0);
        if (_i_ == 3) {
            setSourceEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceEpoch(0);
        if (_i_ == 4) {
            setIsMove(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setIsMove(false);
        if (_i_ == 5) {
            setSplitKey(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSplitKey(Zeze.Net.Binary.Empty);
        if (_i_ == 6) {
            _o_.ReadBean(_TargetBucket, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(getTargetBucket());
        if (_i_ == 7) {
            setNewSourceEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setNewSourceEpoch(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationPlan))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationPlan)_o_;
        if (getMigrationId() != _b_.getMigrationId())
            return false;
        if (getSourceBucketId() != _b_.getSourceBucketId())
            return false;
        if (getSourceEpoch() != _b_.getSourceEpoch())
            return false;
        if (isIsMove() != _b_.isIsMove())
            return false;
        if (!getSplitKey().equals(_b_.getSplitKey()))
            return false;
        if (!_TargetBucket.equals(_b_._TargetBucket))
            return false;
        if (getNewSourceEpoch() != _b_.getNewSourceEpoch())
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _TargetBucket.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _TargetBucket.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getMigrationId() < 0)
            return true;
        if (getSourceBucketId() < 0)
            return true;
        if (getSourceEpoch() < 0)
            return true;
        if (_TargetBucket.negativeCheck())
            return true;
        if (getNewSourceEpoch() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _MigrationId = _o_.ReadLong(_t_); return true;
        case 2: _SourceBucketId = _o_.ReadLong(_t_); return true;
        case 3: _SourceEpoch = _o_.ReadLong(_t_); return true;
        case 4: _IsMove = _o_.ReadBool(_t_); return true;
        case 5: _SplitKey = _o_.ReadBinary(_t_); return true;
        case 6: _TargetBucket.applyDelta(_t_, _o_); return true;
        case 7: _NewSourceEpoch = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setMigrationId(_r_.getLong(_pn_ + "MigrationId"));
        setSourceBucketId(_r_.getLong(_pn_ + "SourceBucketId"));
        setSourceEpoch(_r_.getLong(_pn_ + "SourceEpoch"));
        setIsMove(_r_.getBoolean(_pn_ + "IsMove"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "SplitKey");
            setSplitKey(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        _p_.add("TargetBucket");
        _TargetBucket.decodeResultSet(_p_, _r_);
        _p_.removeLast();
        setNewSourceEpoch(_r_.getLong(_pn_ + "NewSourceEpoch"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "MigrationId", getMigrationId());
        _s_.appendLong(_pn_ + "SourceBucketId", getSourceBucketId());
        _s_.appendLong(_pn_ + "SourceEpoch", getSourceEpoch());
        _s_.appendBoolean(_pn_ + "IsMove", isIsMove());
        _s_.appendBinary(_pn_ + "SplitKey", getSplitKey());
        _p_.add("TargetBucket");
        _TargetBucket.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
        _s_.appendLong(_pn_ + "NewSourceEpoch", getNewSourceEpoch());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "MigrationId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "SourceBucketId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SourceEpoch", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "IsMove", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "SplitKey", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "TargetBucket", "Zeze.Builtin.Dbh2.BBucketMeta", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "NewSourceEpoch", "long", "", ""));
        return _v_;
    }

// 桶迁移协议：Master 为唯一拓扑提交点，每桶至多一个在途迁移
@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 7616479249786104283L;

    private long _MigrationId;
    private long _SourceBucketId;
    private long _SourceEpoch;
    private boolean _IsMove;
    private Zeze.Net.Binary _SplitKey;
    private Zeze.Builtin.Dbh2.BBucketMeta.Data _TargetBucket;
    private long _NewSourceEpoch;

    public long getMigrationId() {
        return _MigrationId;
    }

    public void setMigrationId(long _v_) {
        _MigrationId = _v_;
    }

    public long getSourceBucketId() {
        return _SourceBucketId;
    }

    public void setSourceBucketId(long _v_) {
        _SourceBucketId = _v_;
    }

    public long getSourceEpoch() {
        return _SourceEpoch;
    }

    public void setSourceEpoch(long _v_) {
        _SourceEpoch = _v_;
    }

    public boolean isIsMove() {
        return _IsMove;
    }

    public void setIsMove(boolean _v_) {
        _IsMove = _v_;
    }

    public Zeze.Net.Binary getSplitKey() {
        return _SplitKey;
    }

    public void setSplitKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _SplitKey = _v_;
    }

    public Zeze.Builtin.Dbh2.BBucketMeta.Data getTargetBucket() {
        return _TargetBucket;
    }

    public void setTargetBucket(Zeze.Builtin.Dbh2.BBucketMeta.Data _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _TargetBucket = _v_;
    }

    public long getNewSourceEpoch() {
        return _NewSourceEpoch;
    }

    public void setNewSourceEpoch(long _v_) {
        _NewSourceEpoch = _v_;
    }

    public Data() {
        _SplitKey = Zeze.Net.Binary.Empty;
        _TargetBucket = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
    }

    public Data(long _MigrationId_, long _SourceBucketId_, long _SourceEpoch_, boolean _IsMove_, Zeze.Net.@Nullable Binary _SplitKey_, Zeze.Builtin.Dbh2.BBucketMeta.@Nullable Data _TargetBucket_, long _NewSourceEpoch_) {
        _MigrationId = _MigrationId_;
        _SourceBucketId = _SourceBucketId_;
        _SourceEpoch = _SourceEpoch_;
        _IsMove = _IsMove_;
        if (_SplitKey_ == null)
            _SplitKey_ = Zeze.Net.Binary.Empty;
        _SplitKey = _SplitKey_;
        if (_TargetBucket_ == null)
            _TargetBucket_ = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
        _TargetBucket = _TargetBucket_;
        _NewSourceEpoch = _NewSourceEpoch_;
    }

    @Override
    public void reset() {
        _MigrationId = 0;
        _SourceBucketId = 0;
        _SourceEpoch = 0;
        _IsMove = false;
        _SplitKey = Zeze.Net.Binary.Empty;
        _TargetBucket.reset();
        _NewSourceEpoch = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationPlan toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BMigrationPlan();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BMigrationPlan)_o_);
    }

    public void assign(BMigrationPlan _o_) {
        _MigrationId = _o_.getMigrationId();
        _SourceBucketId = _o_.getSourceBucketId();
        _SourceEpoch = _o_.getSourceEpoch();
        _IsMove = _o_.isIsMove();
        _SplitKey = _o_.getSplitKey();
        _TargetBucket.assign(_o_._TargetBucket.getValue());
        _NewSourceEpoch = _o_.getNewSourceEpoch();
    }

    public void assign(BMigrationPlan.Data _o_) {
        if (_o_ == this)
            return;
        _MigrationId = _o_._MigrationId;
        _SourceBucketId = _o_._SourceBucketId;
        _SourceEpoch = _o_._SourceEpoch;
        _IsMove = _o_._IsMove;
        _SplitKey = _o_._SplitKey;
        _TargetBucket.assign(_o_._TargetBucket);
        _NewSourceEpoch = _o_._NewSourceEpoch;
    }

    @Override
    public BMigrationPlan.Data copy() {
        var _c_ = new BMigrationPlan.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMigrationPlan.Data _a_, BMigrationPlan.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BMigrationPlan.Data clone() {
        return (BMigrationPlan.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationPlan: {\n");
        _s_.append(_i1_).append("MigrationId=").append(_MigrationId).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(_SourceBucketId).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(_SourceEpoch).append(",\n");
        _s_.append(_i1_).append("IsMove=").append(_IsMove).append(",\n");
        _s_.append(_i1_).append("SplitKey=").append(_SplitKey).append(",\n");
        _s_.append(_i1_).append("TargetBucket=");
        _TargetBucket.buildString(_s_, _l_ + 8);
        _s_.append(",\n");
        _s_.append(_i1_).append("NewSourceEpoch=").append(_NewSourceEpoch).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(_SplitKey.size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, _SplitKey.size());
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
            long _x_ = _SourceBucketId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = _SourceEpoch;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = _IsMove;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _SplitKey;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 6, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _TargetBucket.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        {
            long _x_ = _NewSourceEpoch;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.INTEGER);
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
            _MigrationId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _MigrationId = 0;
        if (_i_ == 2) {
            _SourceBucketId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceBucketId = 0;
        if (_i_ == 3) {
            _SourceEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceEpoch = 0;
        if (_i_ == 4) {
            _IsMove = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _IsMove = false;
        if (_i_ == 5) {
            _SplitKey = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SplitKey = Zeze.Net.Binary.Empty;
        if (_i_ == 6) {
            _o_.ReadBean(_TargetBucket, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(_TargetBucket);
        if (_i_ == 7) {
            _NewSourceEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _NewSourceEpoch = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationPlan.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationPlan.Data)_o_;
        if (_MigrationId != _b_._MigrationId)
            return false;
        if (_SourceBucketId != _b_._SourceBucketId)
            return false;
        if (_SourceEpoch != _b_._SourceEpoch)
            return false;
        if (_IsMove != _b_._IsMove)
            return false;
        if (!_SplitKey.equals(_b_._SplitKey))
            return false;
        if (!_TargetBucket.equals(_b_._TargetBucket))
            return false;
        if (_NewSourceEpoch != _b_._NewSourceEpoch)
            return false;
        return true;
    }
}
}
