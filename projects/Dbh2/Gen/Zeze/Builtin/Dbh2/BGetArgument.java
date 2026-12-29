// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

// 桶读写协议：统一携带 ExpectedBucketId + ExpectedEpoch
@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BGetArgument extends Zeze.Transaction.Bean implements BGetArgumentReadOnly {
    public static final long TYPEID = 4922212073054736979L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BGetArgument.class, TYPEID, BGetArgument::new).data(Data.class, Data::new)
            .field(1, "Database", "string")
            .field(2, "Table", "string")
            .field(3, "Key", "binary")
            .field(4, "ExpectedBucketId", "long")
            .field(5, "ExpectedEpoch", "long")
            .build();

    private String _Database;
    private String _Table;
    private Zeze.Net.Binary _Key;
    private long _ExpectedBucketId;
    private long _ExpectedEpoch;

    private static final java.lang.invoke.VarHandle vh_Database;
    private static final java.lang.invoke.VarHandle vh_Table;
    private static final java.lang.invoke.VarHandle vh_Key;
    private static final java.lang.invoke.VarHandle vh_ExpectedBucketId;
    private static final java.lang.invoke.VarHandle vh_ExpectedEpoch;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Database = _l_.findVarHandle(BGetArgument.class, "_Database", String.class);
            vh_Table = _l_.findVarHandle(BGetArgument.class, "_Table", String.class);
            vh_Key = _l_.findVarHandle(BGetArgument.class, "_Key", Zeze.Net.Binary.class);
            vh_ExpectedBucketId = _l_.findVarHandle(BGetArgument.class, "_ExpectedBucketId", long.class);
            vh_ExpectedEpoch = _l_.findVarHandle(BGetArgument.class, "_ExpectedEpoch", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getDatabase() {
        if (!isManaged())
            return _Database;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Database;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
        return log != null ? log.stringValue() : _Database;
    }

    public void setDatabase(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Database = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_Database, _v_));
    }

    @Override
    public String getTable() {
        if (!isManaged())
            return _Table;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Table;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
        return log != null ? log.stringValue() : _Table;
    }

    public void setTable(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Table = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_Table, _v_));
    }

    @Override
    public Zeze.Net.Binary getKey() {
        if (!isManaged())
            return _Key;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Key;
        var log = (Zeze.Transaction.Logs.LogBinary)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Key;
    }

    public void setKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _Key = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogBinary(this, 3, vh_Key, _v_));
    }

    @Override
    public long getExpectedBucketId() {
        if (!isManaged())
            return _ExpectedBucketId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpectedBucketId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 4);
        return log != null ? log.value : _ExpectedBucketId;
    }

    public void setExpectedBucketId(long _v_) {
        if (!isManaged()) {
            _ExpectedBucketId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 4, vh_ExpectedBucketId, _v_));
    }

    @Override
    public long getExpectedEpoch() {
        if (!isManaged())
            return _ExpectedEpoch;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpectedEpoch;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 5);
        return log != null ? log.value : _ExpectedEpoch;
    }

    public void setExpectedEpoch(long _v_) {
        if (!isManaged()) {
            _ExpectedEpoch = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 5, vh_ExpectedEpoch, _v_));
    }

    public BGetArgument() {
        _Database = "";
        _Table = "";
        _Key = Zeze.Net.Binary.Empty;
    }

    public BGetArgument(@Nullable String _Database_, @Nullable String _Table_, Zeze.Net.@Nullable Binary _Key_, long _ExpectedBucketId_, long _ExpectedEpoch_) {
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        if (_Key_ == null)
            _Key_ = Zeze.Net.Binary.Empty;
        _Key = _Key_;
        _ExpectedBucketId = _ExpectedBucketId_;
        _ExpectedEpoch = _ExpectedEpoch_;
    }

    @Override
    public void reset() {
        setDatabase("");
        setTable("");
        setKey(Zeze.Net.Binary.Empty);
        setExpectedBucketId(0);
        setExpectedEpoch(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BGetArgument.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BGetArgument.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BGetArgument.Data)_o_);
    }

    public void assign(BGetArgument.Data _o_) {
        setDatabase(_o_._Database);
        setTable(_o_._Table);
        setKey(_o_._Key);
        setExpectedBucketId(_o_._ExpectedBucketId);
        setExpectedEpoch(_o_._ExpectedEpoch);
        _unknown_ = null;
    }

    public void assign(BGetArgument _o_) {
        if (_o_ == this)
            return;
        setDatabase(_o_.getDatabase());
        setTable(_o_.getTable());
        setKey(_o_.getKey());
        setExpectedBucketId(_o_.getExpectedBucketId());
        setExpectedEpoch(_o_.getExpectedEpoch());
        _unknown_ = _o_._unknown_;
    }

    public BGetArgument copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BGetArgument copy() {
        var _c_ = new BGetArgument();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BGetArgument _a_, BGetArgument _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.BGetArgument: {\n");
        _s_.append(_i1_).append("Database=").append(getDatabase()).append(",\n");
        _s_.append(_i1_).append("Table=").append(getTable()).append(",\n");
        _s_.append(_i1_).append("Key=").append(getKey()).append(",\n");
        _s_.append(_i1_).append("ExpectedBucketId=").append(getExpectedBucketId()).append(",\n");
        _s_.append(_i1_).append("ExpectedEpoch=").append(getExpectedEpoch()).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static final ByteBuffer.PreAllocSize _PRE_ALLOC_SIZE_ = new ByteBuffer.PreAllocSize();

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(getKey().size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, getKey().size());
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
            String _x_ = getDatabase();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getTable();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = getKey();
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            long _x_ = getExpectedBucketId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = getExpectedEpoch();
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
            setDatabase(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDatabase("");
        if (_i_ == 2) {
            setTable(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTable("");
        if (_i_ == 3) {
            setKey(_o_.ReadBinary(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setKey(Zeze.Net.Binary.Empty);
        if (_i_ == 4) {
            setExpectedBucketId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpectedBucketId(0);
        if (_i_ == 5) {
            setExpectedEpoch(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpectedEpoch(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGetArgument))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGetArgument)_o_;
        if (!getDatabase().equals(_b_.getDatabase()))
            return false;
        if (!getTable().equals(_b_.getTable()))
            return false;
        if (!getKey().equals(_b_.getKey()))
            return false;
        if (getExpectedBucketId() != _b_.getExpectedBucketId())
            return false;
        if (getExpectedEpoch() != _b_.getExpectedEpoch())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getExpectedBucketId() < 0)
            return true;
        if (getExpectedEpoch() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Database = _o_.ReadString(_t_); return true;
        case 2: _Table = _o_.ReadString(_t_); return true;
        case 3: _Key = _o_.ReadBinary(_t_); return true;
        case 4: _ExpectedBucketId = _o_.ReadLong(_t_); return true;
        case 5: _ExpectedEpoch = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setDatabase(_r_.getString(_pn_ + "Database"));
        if (getDatabase() == null)
            setDatabase("");
        setTable(_r_.getString(_pn_ + "Table"));
        if (getTable() == null)
            setTable("");
        {
            var _bytes_ = _r_.getBytes(_pn_ + "Key");
            setKey(_bytes_ != null ? new Zeze.Net.Binary(_bytes_) : Zeze.Net.Binary.Empty);
        }
        setExpectedBucketId(_r_.getLong(_pn_ + "ExpectedBucketId"));
        setExpectedEpoch(_r_.getLong(_pn_ + "ExpectedEpoch"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Database", getDatabase());
        _s_.appendString(_pn_ + "Table", getTable());
        _s_.appendBinary(_pn_ + "Key", getKey());
        _s_.appendLong(_pn_ + "ExpectedBucketId", getExpectedBucketId());
        _s_.appendLong(_pn_ + "ExpectedEpoch", getExpectedEpoch());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Database", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Table", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Key", "binary", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "ExpectedBucketId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ExpectedEpoch", "long", "", ""));
        return _v_;
    }

// 桶读写协议：统一携带 ExpectedBucketId + ExpectedEpoch
@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 4922212073054736979L;

    private String _Database;
    private String _Table;
    private Zeze.Net.Binary _Key;
    private long _ExpectedBucketId;
    private long _ExpectedEpoch;

    public String getDatabase() {
        return _Database;
    }

    public void setDatabase(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Database = _v_;
    }

    public String getTable() {
        return _Table;
    }

    public void setTable(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Table = _v_;
    }

    public Zeze.Net.Binary getKey() {
        return _Key;
    }

    public void setKey(Zeze.Net.Binary _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Key = _v_;
    }

    public long getExpectedBucketId() {
        return _ExpectedBucketId;
    }

    public void setExpectedBucketId(long _v_) {
        _ExpectedBucketId = _v_;
    }

    public long getExpectedEpoch() {
        return _ExpectedEpoch;
    }

    public void setExpectedEpoch(long _v_) {
        _ExpectedEpoch = _v_;
    }

    public Data() {
        _Database = "";
        _Table = "";
        _Key = Zeze.Net.Binary.Empty;
    }

    public Data(@Nullable String _Database_, @Nullable String _Table_, Zeze.Net.@Nullable Binary _Key_, long _ExpectedBucketId_, long _ExpectedEpoch_) {
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        if (_Key_ == null)
            _Key_ = Zeze.Net.Binary.Empty;
        _Key = _Key_;
        _ExpectedBucketId = _ExpectedBucketId_;
        _ExpectedEpoch = _ExpectedEpoch_;
    }

    @Override
    public void reset() {
        _Database = "";
        _Table = "";
        _Key = Zeze.Net.Binary.Empty;
        _ExpectedBucketId = 0;
        _ExpectedEpoch = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.BGetArgument toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BGetArgument();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BGetArgument)_o_);
    }

    public void assign(BGetArgument _o_) {
        _Database = _o_.getDatabase();
        _Table = _o_.getTable();
        _Key = _o_.getKey();
        _ExpectedBucketId = _o_.getExpectedBucketId();
        _ExpectedEpoch = _o_.getExpectedEpoch();
    }

    public void assign(BGetArgument.Data _o_) {
        if (_o_ == this)
            return;
        _Database = _o_._Database;
        _Table = _o_._Table;
        _Key = _o_._Key;
        _ExpectedBucketId = _o_._ExpectedBucketId;
        _ExpectedEpoch = _o_._ExpectedEpoch;
    }

    @Override
    public BGetArgument.Data copy() {
        var _c_ = new BGetArgument.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BGetArgument.Data _a_, BGetArgument.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BGetArgument.Data clone() {
        return (BGetArgument.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.BGetArgument: {\n");
        _s_.append(_i1_).append("Database=").append(_Database).append(",\n");
        _s_.append(_i1_).append("Table=").append(_Table).append(",\n");
        _s_.append(_i1_).append("Key=").append(_Key).append(",\n");
        _s_.append(_i1_).append("ExpectedBucketId=").append(_ExpectedBucketId).append(",\n");
        _s_.append(_i1_).append("ExpectedEpoch=").append(_ExpectedEpoch).append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_.get(_Key.size());
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_.record(_s_, _Key.size());
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            String _x_ = _Database;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _Table;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            var _x_ = _Key;
            if (_x_.size() != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteBinary(_x_);
            }
        }
        {
            long _x_ = _ExpectedBucketId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 4, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            long _x_ = _ExpectedEpoch;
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
            _Database = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Database = "";
        if (_i_ == 2) {
            _Table = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Table = "";
        if (_i_ == 3) {
            _Key = _o_.ReadBinary(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Key = Zeze.Net.Binary.Empty;
        if (_i_ == 4) {
            _ExpectedBucketId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ExpectedBucketId = 0;
        if (_i_ == 5) {
            _ExpectedEpoch = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _ExpectedEpoch = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BGetArgument.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BGetArgument.Data)_o_;
        if (!_Database.equals(_b_._Database))
            return false;
        if (!_Table.equals(_b_._Table))
            return false;
        if (!_Key.equals(_b_._Key))
            return false;
        if (_ExpectedBucketId != _b_._ExpectedBucketId)
            return false;
        if (_ExpectedEpoch != _b_._ExpectedEpoch)
            return false;
        return true;
    }
}
}
