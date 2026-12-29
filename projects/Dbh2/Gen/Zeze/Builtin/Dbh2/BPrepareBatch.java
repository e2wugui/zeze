// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BPrepareBatch extends Zeze.Transaction.Collections.MapValueBean implements BPrepareBatchReadOnly {
    public static final long TYPEID = 216908947802855063L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BPrepareBatch.class, TYPEID, BPrepareBatch::new).data(Data.class, Data::new)
            .field(1, "Master", "string")
            .field(2, "Database", "string")
            .field(3, "Table", "string")
            .field(4, "ExpectedBucketId", "long")
            .field(5, "ExpectedEpoch", "long")
            .field(6, "Batch", BBatch.class)
            .build();

    private String _Master;
    private String _Database;
    private String _Table;
    private long _ExpectedBucketId;
    private long _ExpectedEpoch;
    private final Zeze.Transaction.Collections.CollOne<Zeze.Builtin.Dbh2.BBatch> _Batch;

    private static final java.lang.invoke.VarHandle vh_Master;
    private static final java.lang.invoke.VarHandle vh_Database;
    private static final java.lang.invoke.VarHandle vh_Table;
    private static final java.lang.invoke.VarHandle vh_ExpectedBucketId;
    private static final java.lang.invoke.VarHandle vh_ExpectedEpoch;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_Master = _l_.findVarHandle(BPrepareBatch.class, "_Master", String.class);
            vh_Database = _l_.findVarHandle(BPrepareBatch.class, "_Database", String.class);
            vh_Table = _l_.findVarHandle(BPrepareBatch.class, "_Table", String.class);
            vh_ExpectedBucketId = _l_.findVarHandle(BPrepareBatch.class, "_ExpectedBucketId", long.class);
            vh_ExpectedEpoch = _l_.findVarHandle(BPrepareBatch.class, "_ExpectedEpoch", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public String getMaster() {
        if (!isManaged())
            return _Master;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Master;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 1);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 1, vh_Master, _v_));
    }

    @Override
    public String getDatabase() {
        if (!isManaged())
            return _Database;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Database;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 2);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 2, vh_Database, _v_));
    }

    @Override
    public String getTable() {
        if (!isManaged())
            return _Table;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Table;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 3);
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
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 3, vh_Table, _v_));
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

    public Zeze.Builtin.Dbh2.BBatch getBatch() {
        return _Batch.getValue();
    }

    public void setBatch(Zeze.Builtin.Dbh2.BBatch _v_) {
        _Batch.setValue(_v_);
    }

    @Override
    public Zeze.Builtin.Dbh2.BBatchReadOnly getBatchReadOnly() {
        return _Batch.getValue();
    }

    public BPrepareBatch() {
        _Master = "";
        _Database = "";
        _Table = "";
        _Batch = new Zeze.Transaction.Collections.CollOne<>(6, new Zeze.Builtin.Dbh2.BBatch(), Zeze.Builtin.Dbh2.BBatch::new);
    }

    public BPrepareBatch(@Nullable String _Master_, @Nullable String _Database_, @Nullable String _Table_, long _ExpectedBucketId_, long _ExpectedEpoch_) {
        if (_Master_ == null)
            _Master_ = "";
        _Master = _Master_;
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        _ExpectedBucketId = _ExpectedBucketId_;
        _ExpectedEpoch = _ExpectedEpoch_;
        _Batch = new Zeze.Transaction.Collections.CollOne<>(6, new Zeze.Builtin.Dbh2.BBatch(), Zeze.Builtin.Dbh2.BBatch::new);
    }

    @Override
    public void reset() {
        setMaster("");
        setDatabase("");
        setTable("");
        setExpectedBucketId(0);
        setExpectedEpoch(0);
        _Batch.reset();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BPrepareBatch.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BPrepareBatch.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BPrepareBatch.Data)_o_);
    }

    public void assign(BPrepareBatch.Data _o_) {
        setMaster(_o_._Master);
        setDatabase(_o_._Database);
        setTable(_o_._Table);
        setExpectedBucketId(_o_._ExpectedBucketId);
        setExpectedEpoch(_o_._ExpectedEpoch);
        var _d__Batch = new Zeze.Builtin.Dbh2.BBatch();
        _d__Batch.assign(_o_._Batch);
        _Batch.setValue(_d__Batch);
        _unknown_ = null;
    }

    public void assign(BPrepareBatch _o_) {
        if (_o_ == this)
            return;
        setMaster(_o_.getMaster());
        setDatabase(_o_.getDatabase());
        setTable(_o_.getTable());
        setExpectedBucketId(_o_.getExpectedBucketId());
        setExpectedEpoch(_o_.getExpectedEpoch());
        _Batch.assign(_o_._Batch);
        _unknown_ = _o_._unknown_;
    }

    private BPrepareBatch(BPrepareBatch _o_) {
        setMaster(_o_.getMaster());
        setDatabase(_o_.getDatabase());
        setTable(_o_.getTable());
        setExpectedBucketId(_o_.getExpectedBucketId());
        setExpectedEpoch(_o_.getExpectedEpoch());
        _Batch = new Zeze.Transaction.Collections.CollOne<>(6, _o_._Batch.getValue().copy(), Zeze.Builtin.Dbh2.BBatch::new);
        _unknown_ = _o_._unknown_;
    }

    public BPrepareBatch copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BPrepareBatch copy() {
        return new BPrepareBatch(this);
    }

    public static void swap(BPrepareBatch _a_, BPrepareBatch _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.BPrepareBatch: {\n");
        _s_.append(_i1_).append("Master=").append(getMaster()).append(",\n");
        _s_.append(_i1_).append("Database=").append(getDatabase()).append(",\n");
        _s_.append(_i1_).append("Table=").append(getTable()).append(",\n");
        _s_.append(_i1_).append("ExpectedBucketId=").append(getExpectedBucketId()).append(",\n");
        _s_.append(_i1_).append("ExpectedEpoch=").append(getExpectedEpoch()).append(",\n");
        _s_.append(_i1_).append("Batch=");
        _Batch.buildString(_s_, _l_ + 8);
        _s_.append('\n');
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
            String _x_ = getMaster();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getDatabase();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = getTable();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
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
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 6, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Batch.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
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
            setMaster(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setMaster("");
        if (_i_ == 2) {
            setDatabase(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setDatabase("");
        if (_i_ == 3) {
            setTable(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTable("");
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
        if (_i_ == 6) {
            _o_.ReadBean(_Batch, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(getBatch());
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BPrepareBatch))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BPrepareBatch)_o_;
        if (!getMaster().equals(_b_.getMaster()))
            return false;
        if (!getDatabase().equals(_b_.getDatabase()))
            return false;
        if (!getTable().equals(_b_.getTable()))
            return false;
        if (getExpectedBucketId() != _b_.getExpectedBucketId())
            return false;
        if (getExpectedEpoch() != _b_.getExpectedEpoch())
            return false;
        if (!_Batch.equals(_b_._Batch))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Batch.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Batch.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getExpectedBucketId() < 0)
            return true;
        if (getExpectedEpoch() < 0)
            return true;
        if (_Batch.negativeCheck())
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Master = _o_.ReadString(_t_); return true;
        case 2: _Database = _o_.ReadString(_t_); return true;
        case 3: _Table = _o_.ReadString(_t_); return true;
        case 4: _ExpectedBucketId = _o_.ReadLong(_t_); return true;
        case 5: _ExpectedEpoch = _o_.ReadLong(_t_); return true;
        case 6: _Batch.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setMaster(_r_.getString(_pn_ + "Master"));
        if (getMaster() == null)
            setMaster("");
        setDatabase(_r_.getString(_pn_ + "Database"));
        if (getDatabase() == null)
            setDatabase("");
        setTable(_r_.getString(_pn_ + "Table"));
        if (getTable() == null)
            setTable("");
        setExpectedBucketId(_r_.getLong(_pn_ + "ExpectedBucketId"));
        setExpectedEpoch(_r_.getLong(_pn_ + "ExpectedEpoch"));
        _p_.add("Batch");
        _Batch.decodeResultSet(_p_, _r_);
        _p_.removeLast();
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendString(_pn_ + "Master", getMaster());
        _s_.appendString(_pn_ + "Database", getDatabase());
        _s_.appendString(_pn_ + "Table", getTable());
        _s_.appendLong(_pn_ + "ExpectedBucketId", getExpectedBucketId());
        _s_.appendLong(_pn_ + "ExpectedEpoch", getExpectedEpoch());
        _p_.add("Batch");
        _Batch.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Master", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Database", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Table", "string", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(4, "ExpectedBucketId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(5, "ExpectedEpoch", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(6, "Batch", "Zeze.Builtin.Dbh2.BBatch", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 216908947802855063L;

    private String _Master;
    private String _Database;
    private String _Table;
    private long _ExpectedBucketId;
    private long _ExpectedEpoch;
    private Zeze.Builtin.Dbh2.BBatch.Data _Batch;

    public String getMaster() {
        return _Master;
    }

    public void setMaster(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Master = _v_;
    }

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

    public Zeze.Builtin.Dbh2.BBatch.Data getBatch() {
        return _Batch;
    }

    public void setBatch(Zeze.Builtin.Dbh2.BBatch.Data _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Batch = _v_;
    }

    public Data() {
        _Master = "";
        _Database = "";
        _Table = "";
        _Batch = new Zeze.Builtin.Dbh2.BBatch.Data();
    }

    public Data(@Nullable String _Master_, @Nullable String _Database_, @Nullable String _Table_, long _ExpectedBucketId_, long _ExpectedEpoch_, Zeze.Builtin.Dbh2.BBatch.@Nullable Data _Batch_) {
        if (_Master_ == null)
            _Master_ = "";
        _Master = _Master_;
        if (_Database_ == null)
            _Database_ = "";
        _Database = _Database_;
        if (_Table_ == null)
            _Table_ = "";
        _Table = _Table_;
        _ExpectedBucketId = _ExpectedBucketId_;
        _ExpectedEpoch = _ExpectedEpoch_;
        if (_Batch_ == null)
            _Batch_ = new Zeze.Builtin.Dbh2.BBatch.Data();
        _Batch = _Batch_;
    }

    @Override
    public void reset() {
        _Master = "";
        _Database = "";
        _Table = "";
        _ExpectedBucketId = 0;
        _ExpectedEpoch = 0;
        _Batch.reset();
    }

    @Override
    public Zeze.Builtin.Dbh2.BPrepareBatch toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BPrepareBatch();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BPrepareBatch)_o_);
    }

    public void assign(BPrepareBatch _o_) {
        _Master = _o_.getMaster();
        _Database = _o_.getDatabase();
        _Table = _o_.getTable();
        _ExpectedBucketId = _o_.getExpectedBucketId();
        _ExpectedEpoch = _o_.getExpectedEpoch();
        _Batch.assign(_o_._Batch.getValue());
    }

    public void assign(BPrepareBatch.Data _o_) {
        if (_o_ == this)
            return;
        _Master = _o_._Master;
        _Database = _o_._Database;
        _Table = _o_._Table;
        _ExpectedBucketId = _o_._ExpectedBucketId;
        _ExpectedEpoch = _o_._ExpectedEpoch;
        _Batch.assign(_o_._Batch);
    }

    @Override
    public BPrepareBatch.Data copy() {
        var _c_ = new BPrepareBatch.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BPrepareBatch.Data _a_, BPrepareBatch.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BPrepareBatch.Data clone() {
        return (BPrepareBatch.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.BPrepareBatch: {\n");
        _s_.append(_i1_).append("Master=").append(_Master).append(",\n");
        _s_.append(_i1_).append("Database=").append(_Database).append(",\n");
        _s_.append(_i1_).append("Table=").append(_Table).append(",\n");
        _s_.append(_i1_).append("ExpectedBucketId=").append(_ExpectedBucketId).append(",\n");
        _s_.append(_i1_).append("ExpectedEpoch=").append(_ExpectedEpoch).append(",\n");
        _s_.append(_i1_).append("Batch=");
        _Batch.buildString(_s_, _l_ + 8);
        _s_.append('\n');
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
            String _x_ = _Master;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _Database;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
            }
        }
        {
            String _x_ = _Table;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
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
        {
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 6, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Batch.encode(_o_);
            if (_b_ + 1 == _o_.WriteIndex)
                _o_.WriteIndex = _a_;
            else
                _i_ = _j_;
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        if (_i_ == 1) {
            _Master = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Master = "";
        if (_i_ == 2) {
            _Database = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Database = "";
        if (_i_ == 3) {
            _Table = _o_.ReadString(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Table = "";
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
        if (_i_ == 6) {
            _o_.ReadBean(_Batch, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(_Batch);
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BPrepareBatch.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BPrepareBatch.Data)_o_;
        if (!_Master.equals(_b_._Master))
            return false;
        if (!_Database.equals(_b_._Database))
            return false;
        if (!_Table.equals(_b_._Table))
            return false;
        if (_ExpectedBucketId != _b_._ExpectedBucketId)
            return false;
        if (_ExpectedEpoch != _b_._ExpectedEpoch)
            return false;
        if (!_Batch.equals(_b_._Batch))
            return false;
        return true;
    }
}
}
