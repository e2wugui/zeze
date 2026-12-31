// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BBeginMigration extends Zeze.Transaction.Bean implements BBeginMigrationReadOnly {
    public static final long TYPEID = -3110601365669229943L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BBeginMigration.class, TYPEID, BBeginMigration::new, Data.class, Data::new)
            .field(1, "DatabaseName", "string")
            .field(2, "TableName", "string")
            .field(3, "SourceBucketId", "long")
            .field(4, "SourceEpoch", "long")
            .field(5, "IsMove", "bool")
            .field(6, "SplitKey", "binary")
            .field(7, "BalanceMoveLoad", "double")
            .build();

    private String _DatabaseName;
    private String _TableName;
    private long _SourceBucketId;
    private long _SourceEpoch;
    private boolean _IsMove;
    private Zeze.Net.Binary _SplitKey;
    private double _BalanceMoveLoad;

    private static final java.lang.invoke.VarHandle vh_DatabaseName;
    private static final java.lang.invoke.VarHandle vh_TableName;
    private static final java.lang.invoke.VarHandle vh_SourceBucketId;
    private static final java.lang.invoke.VarHandle vh_SourceEpoch;
    private static final java.lang.invoke.VarHandle vh_IsMove;
    private static final java.lang.invoke.VarHandle vh_SplitKey;
    private static final java.lang.invoke.VarHandle vh_BalanceMoveLoad;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_DatabaseName = _l_.findVarHandle(BBeginMigration.class, "_DatabaseName", String.class);
            vh_TableName = _l_.findVarHandle(BBeginMigration.class, "_TableName", String.class);
            vh_SourceBucketId = _l_.findVarHandle(BBeginMigration.class, "_SourceBucketId", long.class);
            vh_SourceEpoch = _l_.findVarHandle(BBeginMigration.class, "_SourceEpoch", long.class);
            vh_IsMove = _l_.findVarHandle(BBeginMigration.class, "_IsMove", boolean.class);
            vh_SplitKey = _l_.findVarHandle(BBeginMigration.class, "_SplitKey", Zeze.Net.Binary.class);
            vh_BalanceMoveLoad = _l_.findVarHandle(BBeginMigration.class, "_BalanceMoveLoad", double.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getDatabaseName() {
        if (!isManaged())
            return _DatabaseName;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _DatabaseName;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
        return log != null ? log.stringValue() : _DatabaseName;
    }

    public void setDatabaseName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _DatabaseName = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_DatabaseName, _v_));
    }

    @Override
    public String getTableName() {
        if (!isManaged())
            return _TableName;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _TableName;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _TableName;
    }

    public void setTableName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _TableName = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_TableName, _v_));
    }

    @Override
    public long getSourceBucketId() {
        if (!isManaged())
            return _SourceBucketId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceBucketId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _SourceBucketId;
    }

    public void setSourceBucketId(long _v_) {
        if (!isManaged()) {
            _SourceBucketId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_SourceBucketId, _v_));
    }

    @Override
    public long getSourceEpoch() {
        if (!isManaged())
            return _SourceEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _SourceEpoch;
    }

    public void setSourceEpoch(long _v_) {
        if (!isManaged()) {
            _SourceEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_SourceEpoch, _v_));
    }

    @Override
    public boolean isIsMove() {
        if (!isManaged())
            return _IsMove;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _IsMove;
        var log = (Zeze.Transaction.Logs.LogBool)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _IsMove;
    }

    public void setIsMove(boolean _v_) {
        if (!isManaged()) {
            _IsMove = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBool(this, 5, vh_IsMove, _v_));
    }

    @Override
    public Zeze.Net.Binary getSplitKey() {
        if (!isManaged())
            return _SplitKey;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SplitKey;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 6);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 6, vh_SplitKey, _v_));
    }

    @Override
    public double getBalanceMoveLoad() {
        if (!isManaged())
            return _BalanceMoveLoad;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _BalanceMoveLoad;
        var log = (Zeze.Transaction.Logs.LogDouble)_t_.getLog(objectId() + 7);
        return log != null ? log.value : _BalanceMoveLoad;
    }

    public void setBalanceMoveLoad(double _v_) {
        if (!isManaged()) {
            _BalanceMoveLoad = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogDouble(this, 7, vh_BalanceMoveLoad, _v_));
    }

    public BBeginMigration() {
        _DatabaseName = "";
        _TableName = "";
        _SplitKey = Zeze.Net.Binary.Empty;
    }

    public BBeginMigration(@Nullable String _DatabaseName_, @Nullable String _TableName_, long _SourceBucketId_, long _SourceEpoch_, boolean _IsMove_, Zeze.Net.@Nullable Binary _SplitKey_, double _BalanceMoveLoad_) {
        if (_DatabaseName_ == null)
            _DatabaseName_ = "";
        _DatabaseName = _DatabaseName_;
        if (_TableName_ == null)
            _TableName_ = "";
        _TableName = _TableName_;
        _SourceBucketId = _SourceBucketId_;
        _SourceEpoch = _SourceEpoch_;
        _IsMove = _IsMove_;
        if (_SplitKey_ == null)
            _SplitKey_ = Zeze.Net.Binary.Empty;
        _SplitKey = _SplitKey_;
        _BalanceMoveLoad = _BalanceMoveLoad_;
    }

    @Override
    public void reset() {
        setDatabaseName("");
        setTableName("");
        setSourceBucketId(0);
        setSourceEpoch(0);
        setIsMove(false);
        setSplitKey(Zeze.Net.Binary.Empty);
        setBalanceMoveLoad(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BBeginMigration.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BBeginMigration.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BBeginMigration.Data)_o_);
    }

    public void assign(BBeginMigration.Data _o_) {
        setDatabaseName(_o_._DatabaseName);
        setTableName(_o_._TableName);
        setSourceBucketId(_o_._SourceBucketId);
        setSourceEpoch(_o_._SourceEpoch);
        setIsMove(_o_._IsMove);
        setSplitKey(_o_._SplitKey);
        setBalanceMoveLoad(_o_._BalanceMoveLoad);
        _unknown_ = null;
    }

    public void assign(BBeginMigration _o_) {
        if (_o_ == this)
            return;
        setDatabaseName(_o_.getDatabaseName());
        setTableName(_o_.getTableName());
        setSourceBucketId(_o_.getSourceBucketId());
        setSourceEpoch(_o_.getSourceEpoch());
        setIsMove(_o_.isIsMove());
        setSplitKey(_o_.getSplitKey());
        setBalanceMoveLoad(_o_.getBalanceMoveLoad());
        _unknown_ = _o_._unknown_;
    }

    public BBeginMigration copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BBeginMigration copy() {
        var _c_ = new BBeginMigration();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BBeginMigration _a_, BBeginMigration _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BBeginMigration: {\n");
        _s_.append(_i1_).append("DatabaseName=").append(getDatabaseName()).append(",\n");
        _s_.append(_i1_).append("TableName=").append(getTableName()).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(getSourceBucketId()).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(getSourceEpoch()).append(",\n");
        _s_.append(_i1_).append("IsMove=").append(isIsMove()).append(",\n");
        _s_.append(_i1_).append("SplitKey=").append(getSplitKey()).append(",\n");
        _s_.append(_i1_).append("BalanceMoveLoad=").append(getBalanceMoveLoad()).append('\n');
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
            String _x_ = getDatabaseName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getTableName();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            long _x_ = getSourceBucketId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSourceEpoch();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = isIsMove();
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = getSplitKey();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            double _x_ = getBalanceMoveLoad();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.DOUBLE);
                _o_.WriteDouble(_x_);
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
            setDatabaseName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDatabaseName("");
        if (_i_ == 2) {
            setTableName(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTableName("");
        if (_i_ == 3) {
            setSourceBucketId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceBucketId(0);
        if (_i_ == 4) {
            setSourceEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceEpoch(0);
        if (_i_ == 5) {
            setIsMove(_o_.ReadBool(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setIsMove(false);
        if (_i_ == 6) {
            setSplitKey(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSplitKey(Zeze.Net.Binary.Empty);
        if (_i_ == 7) {
            setBalanceMoveLoad(_o_.ReadDouble(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setBalanceMoveLoad(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BBeginMigration))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BBeginMigration)_o_;
        if (!getDatabaseName().equals(_b_.getDatabaseName()))
            return false;
        if (!getTableName().equals(_b_.getTableName()))
            return false;
        if (getSourceBucketId() != _b_.getSourceBucketId())
            return false;
        if (getSourceEpoch() != _b_.getSourceEpoch())
            return false;
        if (isIsMove() != _b_.isIsMove())
            return false;
        if (!getSplitKey().equals(_b_.getSplitKey()))
            return false;
        if (getBalanceMoveLoad() != _b_.getBalanceMoveLoad())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getSourceBucketId() < 0)
            return true;
        if (getSourceEpoch() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _DatabaseName = _o_.ReadString(_t_); return true;
        case 2: _TableName = _o_.ReadString(_t_); return true;
        case 3: _SourceBucketId = _o_.ReadLong(_t_); return true;
        case 4: _SourceEpoch = _o_.ReadLong(_t_); return true;
        case 5: _IsMove = _o_.ReadBool(_t_); return true;
        case 6: _SplitKey = _o_.ReadBinary(_t_); return true;
        case 7: _BalanceMoveLoad = _o_.ReadDouble(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setDatabaseName(_r_.getString(_pn_ + "DatabaseName"));
        if (getDatabaseName() == null)
            setDatabaseName("");
        setTableName(_r_.getString(_pn_ + "TableName"));
        if (getTableName() == null)
            setTableName("");
        setSourceBucketId(_r_.getLong(_pn_ + "SourceBucketId"));
        setSourceEpoch(_r_.getLong(_pn_ + "SourceEpoch"));
        setIsMove(_r_.getBoolean(_pn_ + "IsMove"));
        {
            var _bytes_ = _r_.getBytes(_pn_ + "SplitKey");
            setSplitKey(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        setBalanceMoveLoad(_r_.getDouble(_pn_ + "BalanceMoveLoad"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "DatabaseName", getDatabaseName());
        _s_.appendString(_pn_ + "TableName", getTableName());
        _s_.appendLong(_pn_ + "SourceBucketId", getSourceBucketId());
        _s_.appendLong(_pn_ + "SourceEpoch", getSourceEpoch());
        _s_.appendBoolean(_pn_ + "IsMove", isIsMove());
        _s_.appendBinary(_pn_ + "SplitKey", getSplitKey());
        _s_.appendDouble(_pn_ + "BalanceMoveLoad", getBalanceMoveLoad());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "DatabaseName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TableName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SourceBucketId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "SourceEpoch", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "IsMove", "bool", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "SplitKey", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(7, "BalanceMoveLoad", "double", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -3110601365669229943L;

    private String _DatabaseName;
    private String _TableName;
    private long _SourceBucketId;
    private long _SourceEpoch;
    private boolean _IsMove;
    private Zeze.Net.Binary _SplitKey;
    private double _BalanceMoveLoad;

    public String getDatabaseName() {
        return _DatabaseName;
    }

    public void setDatabaseName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _DatabaseName = _v_;
    }

    public String getTableName() {
        return _TableName;
    }

    public void setTableName(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _TableName = _v_;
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

    public double getBalanceMoveLoad() {
        return _BalanceMoveLoad;
    }

    public void setBalanceMoveLoad(double _v_) {
        _BalanceMoveLoad = _v_;
    }

    public Data() {
        _DatabaseName = "";
        _TableName = "";
        _SplitKey = Zeze.Net.Binary.Empty;
    }

    public Data(@Nullable String _DatabaseName_, @Nullable String _TableName_, long _SourceBucketId_, long _SourceEpoch_, boolean _IsMove_, Zeze.Net.@Nullable Binary _SplitKey_, double _BalanceMoveLoad_) {
        if (_DatabaseName_ == null)
            _DatabaseName_ = "";
        _DatabaseName = _DatabaseName_;
        if (_TableName_ == null)
            _TableName_ = "";
        _TableName = _TableName_;
        _SourceBucketId = _SourceBucketId_;
        _SourceEpoch = _SourceEpoch_;
        _IsMove = _IsMove_;
        if (_SplitKey_ == null)
            _SplitKey_ = Zeze.Net.Binary.Empty;
        _SplitKey = _SplitKey_;
        _BalanceMoveLoad = _BalanceMoveLoad_;
    }

    @Override
    public void reset() {
        _DatabaseName = "";
        _TableName = "";
        _SourceBucketId = 0;
        _SourceEpoch = 0;
        _IsMove = false;
        _SplitKey = Zeze.Net.Binary.Empty;
        _BalanceMoveLoad = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BBeginMigration toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BBeginMigration();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BBeginMigration)_o_);
    }

    public void assign(BBeginMigration _o_) {
        _DatabaseName = _o_.getDatabaseName();
        _TableName = _o_.getTableName();
        _SourceBucketId = _o_.getSourceBucketId();
        _SourceEpoch = _o_.getSourceEpoch();
        _IsMove = _o_.isIsMove();
        _SplitKey = _o_.getSplitKey();
        _BalanceMoveLoad = _o_.getBalanceMoveLoad();
    }

    public void assign(BBeginMigration.Data _o_) {
        if (_o_ == this)
            return;
        _DatabaseName = _o_._DatabaseName;
        _TableName = _o_._TableName;
        _SourceBucketId = _o_._SourceBucketId;
        _SourceEpoch = _o_._SourceEpoch;
        _IsMove = _o_._IsMove;
        _SplitKey = _o_._SplitKey;
        _BalanceMoveLoad = _o_._BalanceMoveLoad;
    }

    @Override
    public BBeginMigration.Data copy() {
        var _c_ = new BBeginMigration.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BBeginMigration.Data _a_, BBeginMigration.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BBeginMigration.Data clone() {
        return (BBeginMigration.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BBeginMigration: {\n");
        _s_.append(_i1_).append("DatabaseName=").append(_DatabaseName).append(",\n");
        _s_.append(_i1_).append("TableName=").append(_TableName).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(_SourceBucketId).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(_SourceEpoch).append(",\n");
        _s_.append(_i1_).append("IsMove=").append(_IsMove).append(",\n");
        _s_.append(_i1_).append("SplitKey=").append(_SplitKey).append(",\n");
        _s_.append(_i1_).append("BalanceMoveLoad=").append(_BalanceMoveLoad).append('\n');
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
            String _x_ = _DatabaseName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _TableName;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            long _x_ = _SourceBucketId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = _SourceEpoch;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            boolean _x_ = _IsMove;
            if (_x_) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
                _o_.WriteByte(1);
            }
        }
        {
            var _x_ = _SplitKey;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 6, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            double _x_ = _BalanceMoveLoad;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 7, ByteBuffer.DOUBLE);
                _o_.WriteDouble(_x_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _DatabaseName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _DatabaseName = "";
        if (_i_ == 2) {
            _TableName = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _TableName = "";
        if (_i_ == 3) {
            _SourceBucketId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceBucketId = 0;
        if (_i_ == 4) {
            _SourceEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceEpoch = 0;
        if (_i_ == 5) {
            _IsMove = _o_.ReadBool(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _IsMove = false;
        if (_i_ == 6) {
            _SplitKey = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SplitKey = Zeze.Net.Binary.Empty;
        if (_i_ == 7) {
            _BalanceMoveLoad = _o_.ReadDouble(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _BalanceMoveLoad = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BBeginMigration.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BBeginMigration.Data)_o_;
        if (!_DatabaseName.equals(_b_._DatabaseName))
            return false;
        if (!_TableName.equals(_b_._TableName))
            return false;
        if (_SourceBucketId != _b_._SourceBucketId)
            return false;
        if (_SourceEpoch != _b_._SourceEpoch)
            return false;
        if (_IsMove != _b_._IsMove)
            return false;
        if (!_SplitKey.equals(_b_._SplitKey))
            return false;
        if (_BalanceMoveLoad != _b_._BalanceMoveLoad)
            return false;
        return true;
    }
}
}
