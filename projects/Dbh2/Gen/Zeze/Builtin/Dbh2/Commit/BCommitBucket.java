// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Commit;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BCommitBucket extends Zeze.Transaction.Bean implements BCommitBucketReadOnly {
    public static final long TYPEID = 8557193439362104488L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BCommitBucket.class, TYPEID, BCommitBucket::new).data(Data.class, Data::new)
            .field(1, "Database", "string")
            .field(2, "Table", "string")
            .field(3, "BucketId", "long")
            .build();

    private String _Database;
    private String _Table;
    private long _BucketId;

    private static final java.lang.invoke.VarHandle vh_Database;
    private static final java.lang.invoke.VarHandle vh_Table;
    private static final java.lang.invoke.VarHandle vh_BucketId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Database = _l_.findVarHandle(BCommitBucket.class, "_Database", String.class);
            vh_Table = _l_.findVarHandle(BCommitBucket.class, "_Table", String.class);
            vh_BucketId = _l_.findVarHandle(BCommitBucket.class, "_BucketId", long.class);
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
    public long getBucketId() {
        if (!isManaged())
            return _BucketId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _BucketId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _BucketId;
    }

    public void setBucketId(long _v_) {
        if (!isManaged()) {
            _BucketId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 3, vh_BucketId, _v_));
    }

    public BCommitBucket() {
        _Database = "";
        _Table = "";
    }

    public BCommitBucket(@Nullable String _Database_, @Nullable String _Table_, long _BucketId_) {
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        _BucketId = _BucketId_;
    }

    @Override
    public void reset() {
        setDatabase("");
        setTable("");
        setBucketId(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Commit.BCommitBucket.Data)_o_);
    }

    public void assign(BCommitBucket.Data _o_) {
        setDatabase(_o_._Database);
        setTable(_o_._Table);
        setBucketId(_o_._BucketId);
        _unknown_ = null;
    }

    public void assign(BCommitBucket _o_) {
        if (_o_ == this)
            return;
        setDatabase(_o_.getDatabase());
        setTable(_o_.getTable());
        setBucketId(_o_.getBucketId());
        _unknown_ = _o_._unknown_;
    }

    public BCommitBucket copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BCommitBucket copy() {
        var _c_ = new BCommitBucket();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitBucket _a_, BCommitBucket _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BCommitBucket: {\n");
        _s_.append(_i1_).append("Database=").append(getDatabase()).append(",\n");
        _s_.append(_i1_).append("Table=").append(getTable()).append(",\n");
        _s_.append(_i1_).append("BucketId=").append(getBucketId()).append('\n');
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
            long _x_ = getBucketId();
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
            setBucketId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setBucketId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitBucket))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitBucket)_o_;
        if (!getDatabase().equals(_b_.getDatabase()))
            return false;
        if (!getTable().equals(_b_.getTable()))
            return false;
        if (getBucketId() != _b_.getBucketId())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getBucketId() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Database = _o_.ReadString(_t_); return true;
        case 2: _Table = _o_.ReadString(_t_); return true;
        case 3: _BucketId = _o_.ReadLong(_t_); return true;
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
        setBucketId(_r_.getLong(_pn_ + "BucketId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Database", getDatabase());
        _s_.appendString(_pn_ + "Table", getTable());
        _s_.appendLong(_pn_ + "BucketId", getBucketId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Database", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Table", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "BucketId", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 8557193439362104488L;

    private String _Database;
    private String _Table;
    private long _BucketId;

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

    public long getBucketId() {
        return _BucketId;
    }

    public void setBucketId(long _v_) {
        _BucketId = _v_;
    }

    public Data() {
        _Database = "";
        _Table = "";
    }

    public Data(@Nullable String _Database_, @Nullable String _Table_, long _BucketId_) {
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        _BucketId = _BucketId_;
    }

    @Override
    public void reset() {
        _Database = "";
        _Table = "";
        _BucketId = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Commit.BCommitBucket toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Commit.BCommitBucket();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BCommitBucket)_o_);
    }

    public void assign(BCommitBucket _o_) {
        _Database = _o_.getDatabase();
        _Table = _o_.getTable();
        _BucketId = _o_.getBucketId();
    }

    public void assign(BCommitBucket.Data _o_) {
        if (_o_ == this)
            return;
        _Database = _o_._Database;
        _Table = _o_._Table;
        _BucketId = _o_._BucketId;
    }

    @Override
    public BCommitBucket.Data copy() {
        var _c_ = new BCommitBucket.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BCommitBucket.Data _a_, BCommitBucket.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BCommitBucket.Data clone() {
        return (BCommitBucket.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Commit.BCommitBucket: {\n");
        _s_.append(_i1_).append("Database=").append(_Database).append(",\n");
        _s_.append(_i1_).append("Table=").append(_Table).append(",\n");
        _s_.append(_i1_).append("BucketId=").append(_BucketId).append('\n');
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
            long _x_ = _BucketId;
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
            _BucketId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _BucketId = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BCommitBucket.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BCommitBucket.Data)_o_;
        if (!_Database.equals(_b_._Database))
            return false;
        if (!_Table.equals(_b_._Table))
            return false;
        if (_BucketId != _b_._BucketId)
            return false;
        return true;
    }
}
}
