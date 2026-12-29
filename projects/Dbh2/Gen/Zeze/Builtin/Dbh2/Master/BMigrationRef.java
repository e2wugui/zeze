// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BMigrationRef extends Zeze.Transaction.Bean implements BMigrationRefReadOnly {
    public static final long TYPEID = 3032634174288716489L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BMigrationRef.class, TYPEID, BMigrationRef::new).data(Data.class, Data::new)
            .field(1, "DatabaseName", "string")
            .field(2, "TableName", "string")
            .field(3, "SourceBucketId", "long")
            .field(4, "MigrationId", "long")
            .field(5, "SourceEpoch", "long")
            .build();

    private String _DatabaseName;
    private String _TableName;
    private long _SourceBucketId;
    private long _MigrationId;
    private long _SourceEpoch;

    private static final java.lang.invoke.VarHandle vh_DatabaseName;
    private static final java.lang.invoke.VarHandle vh_TableName;
    private static final java.lang.invoke.VarHandle vh_SourceBucketId;
    private static final java.lang.invoke.VarHandle vh_MigrationId;
    private static final java.lang.invoke.VarHandle vh_SourceEpoch;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_DatabaseName = _l_.findVarHandle(BMigrationRef.class, "_DatabaseName", String.class);
            vh_TableName = _l_.findVarHandle(BMigrationRef.class, "_TableName", String.class);
            vh_SourceBucketId = _l_.findVarHandle(BMigrationRef.class, "_SourceBucketId", long.class);
            vh_MigrationId = _l_.findVarHandle(BMigrationRef.class, "_MigrationId", long.class);
            vh_SourceEpoch = _l_.findVarHandle(BMigrationRef.class, "_SourceEpoch", long.class);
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
    public long getMigrationId() {
        if (!isManaged())
            return _MigrationId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _MigrationId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _MigrationId;
    }

    public void setMigrationId(long _v_) {
        if (!isManaged()) {
            _MigrationId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_MigrationId, _v_));
    }

    @Override
    public long getSourceEpoch() {
        if (!isManaged())
            return _SourceEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _SourceEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _SourceEpoch;
    }

    public void setSourceEpoch(long _v_) {
        if (!isManaged()) {
            _SourceEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_SourceEpoch, _v_));
    }

    public BMigrationRef() {
        _DatabaseName = "";
        _TableName = "";
    }

    public BMigrationRef(@Nullable String _DatabaseName_, @Nullable String _TableName_, long _SourceBucketId_, long _MigrationId_, long _SourceEpoch_) {
        if (_DatabaseName_ == null)
            _DatabaseName_ = "";
        _DatabaseName = _DatabaseName_;
        if (_TableName_ == null)
            _TableName_ = "";
        _TableName = _TableName_;
        _SourceBucketId = _SourceBucketId_;
        _MigrationId = _MigrationId_;
        _SourceEpoch = _SourceEpoch_;
    }

    @Override
    public void reset() {
        setDatabaseName("");
        setTableName("");
        setSourceBucketId(0);
        setMigrationId(0);
        setSourceEpoch(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationRef.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BMigrationRef.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BMigrationRef.Data)_o_);
    }

    public void assign(BMigrationRef.Data _o_) {
        setDatabaseName(_o_._DatabaseName);
        setTableName(_o_._TableName);
        setSourceBucketId(_o_._SourceBucketId);
        setMigrationId(_o_._MigrationId);
        setSourceEpoch(_o_._SourceEpoch);
        _unknown_ = null;
    }

    public void assign(BMigrationRef _o_) {
        if (_o_ == this)
            return;
        setDatabaseName(_o_.getDatabaseName());
        setTableName(_o_.getTableName());
        setSourceBucketId(_o_.getSourceBucketId());
        setMigrationId(_o_.getMigrationId());
        setSourceEpoch(_o_.getSourceEpoch());
        _unknown_ = _o_._unknown_;
    }

    public BMigrationRef copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BMigrationRef copy() {
        var _c_ = new BMigrationRef();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMigrationRef _a_, BMigrationRef _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationRef: {\n");
        _s_.append(_i1_).append("DatabaseName=").append(getDatabaseName()).append(",\n");
        _s_.append(_i1_).append("TableName=").append(getTableName()).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(getSourceBucketId()).append(",\n");
        _s_.append(_i1_).append("MigrationId=").append(getMigrationId()).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(getSourceEpoch()).append('\n');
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
            long _x_ = getMigrationId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getSourceEpoch();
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
            setMigrationId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMigrationId(0);
        if (_i_ == 5) {
            setSourceEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setSourceEpoch(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationRef))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationRef)_o_;
        if (!getDatabaseName().equals(_b_.getDatabaseName()))
            return false;
        if (!getTableName().equals(_b_.getTableName()))
            return false;
        if (getSourceBucketId() != _b_.getSourceBucketId())
            return false;
        if (getMigrationId() != _b_.getMigrationId())
            return false;
        if (getSourceEpoch() != _b_.getSourceEpoch())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getSourceBucketId() < 0)
            return true;
        if (getMigrationId() < 0)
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
        case 4: _MigrationId = _o_.ReadLong(_t_); return true;
        case 5: _SourceEpoch = _o_.ReadLong(_t_); return true;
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
        setMigrationId(_r_.getLong(_pn_ + "MigrationId"));
        setSourceEpoch(_r_.getLong(_pn_ + "SourceEpoch"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "DatabaseName", getDatabaseName());
        _s_.appendString(_pn_ + "TableName", getTableName());
        _s_.appendLong(_pn_ + "SourceBucketId", getSourceBucketId());
        _s_.appendLong(_pn_ + "MigrationId", getMigrationId());
        _s_.appendLong(_pn_ + "SourceEpoch", getSourceEpoch());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "DatabaseName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "TableName", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "SourceBucketId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "MigrationId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "SourceEpoch", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 3032634174288716489L;

    private String _DatabaseName;
    private String _TableName;
    private long _SourceBucketId;
    private long _MigrationId;
    private long _SourceEpoch;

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

    public long getMigrationId() {
        return _MigrationId;
    }

    public void setMigrationId(long _v_) {
        _MigrationId = _v_;
    }

    public long getSourceEpoch() {
        return _SourceEpoch;
    }

    public void setSourceEpoch(long _v_) {
        _SourceEpoch = _v_;
    }

    public Data() {
        _DatabaseName = "";
        _TableName = "";
    }

    public Data(@Nullable String _DatabaseName_, @Nullable String _TableName_, long _SourceBucketId_, long _MigrationId_, long _SourceEpoch_) {
        if (_DatabaseName_ == null)
            _DatabaseName_ = "";
        _DatabaseName = _DatabaseName_;
        if (_TableName_ == null)
            _TableName_ = "";
        _TableName = _TableName_;
        _SourceBucketId = _SourceBucketId_;
        _MigrationId = _MigrationId_;
        _SourceEpoch = _SourceEpoch_;
    }

    @Override
    public void reset() {
        _DatabaseName = "";
        _TableName = "";
        _SourceBucketId = 0;
        _MigrationId = 0;
        _SourceEpoch = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BMigrationRef toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BMigrationRef();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BMigrationRef)_o_);
    }

    public void assign(BMigrationRef _o_) {
        _DatabaseName = _o_.getDatabaseName();
        _TableName = _o_.getTableName();
        _SourceBucketId = _o_.getSourceBucketId();
        _MigrationId = _o_.getMigrationId();
        _SourceEpoch = _o_.getSourceEpoch();
    }

    public void assign(BMigrationRef.Data _o_) {
        if (_o_ == this)
            return;
        _DatabaseName = _o_._DatabaseName;
        _TableName = _o_._TableName;
        _SourceBucketId = _o_._SourceBucketId;
        _MigrationId = _o_._MigrationId;
        _SourceEpoch = _o_._SourceEpoch;
    }

    @Override
    public BMigrationRef.Data copy() {
        var _c_ = new BMigrationRef.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BMigrationRef.Data _a_, BMigrationRef.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BMigrationRef.Data clone() {
        return (BMigrationRef.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BMigrationRef: {\n");
        _s_.append(_i1_).append("DatabaseName=").append(_DatabaseName).append(",\n");
        _s_.append(_i1_).append("TableName=").append(_TableName).append(",\n");
        _s_.append(_i1_).append("SourceBucketId=").append(_SourceBucketId).append(",\n");
        _s_.append(_i1_).append("MigrationId=").append(_MigrationId).append(",\n");
        _s_.append(_i1_).append("SourceEpoch=").append(_SourceEpoch).append('\n');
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
            long _x_ = _MigrationId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = _SourceEpoch;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 5, ByteBuffer.INTEGER);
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
            _MigrationId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _MigrationId = 0;
        if (_i_ == 5) {
            _SourceEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _SourceEpoch = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BMigrationRef.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BMigrationRef.Data)_o_;
        if (!_DatabaseName.equals(_b_._DatabaseName))
            return false;
        if (!_TableName.equals(_b_._TableName))
            return false;
        if (_SourceBucketId != _b_._SourceBucketId)
            return false;
        if (_MigrationId != _b_._MigrationId)
            return false;
        if (_SourceEpoch != _b_._SourceEpoch)
            return false;
        return true;
    }
}
}
