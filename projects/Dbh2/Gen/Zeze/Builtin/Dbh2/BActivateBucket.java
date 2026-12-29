// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BActivateBucket extends Zeze.Transaction.Bean implements BActivateBucketReadOnly {
    public static final long TYPEID = 2980618162062154829L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BActivateBucket.class, TYPEID, BActivateBucket::new).data(Data.class, Data::new)
            .field(1, "MigrationId", "long")
            .field(2, "SourceTerm", "long")
            .field(3, "Meta", BBucketMeta.class)
            .build();

    private long _MigrationId;
    private long _SourceTerm;
    private final Zeze.Transaction.Collections.CollOne<Zeze.Builtin.Dbh2.BBucketMeta> _Meta;

    private static final java.lang.invoke.VarHandle vh_MigrationId;
    private static final java.lang.invoke.VarHandle vh_SourceTerm;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_MigrationId = _l_.findVarHandle(BActivateBucket.class, "_MigrationId", long.class);
            vh_SourceTerm = _l_.findVarHandle(BActivateBucket.class, "_SourceTerm", long.class);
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

    public Zeze.Builtin.Dbh2.BBucketMeta getMeta() {
        return _Meta.getValue();
    }

    public void setMeta(Zeze.Builtin.Dbh2.BBucketMeta _v_) {
        _Meta.setValue(_v_);
    }

    @Override
    public Zeze.Builtin.Dbh2.BBucketMetaReadOnly getMetaReadOnly() {
        return _Meta.getValue();
    }

    public BActivateBucket() {
        _Meta = new Zeze.Transaction.Collections.CollOne<>(3, new Zeze.Builtin.Dbh2.BBucketMeta(), Zeze.Builtin.Dbh2.BBucketMeta::new);
    }

    public BActivateBucket(long _MigrationId_, long _SourceTerm_) {
        _MigrationId = _MigrationId_;
        _SourceTerm = _SourceTerm_;
        _Meta = new Zeze.Transaction.Collections.CollOne<>(3, new Zeze.Builtin.Dbh2.BBucketMeta(), Zeze.Builtin.Dbh2.BBucketMeta::new);
    }

    @Override
    public void reset() {
        setMigrationId(0);
        setSourceTerm(0);
        _Meta.reset();
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.BActivateBucket.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.BActivateBucket.Data)_o_);
    }

    public void assign(BActivateBucket.Data _o_) {
        setMigrationId(_o_._MigrationId);
        setSourceTerm(_o_._SourceTerm);
        var _d__Meta = new Zeze.Builtin.Dbh2.BBucketMeta();
        _d__Meta.assign(_o_._Meta);
        _Meta.setValue(_d__Meta);
        _unknown_ = null;
    }

    public void assign(BActivateBucket _o_) {
        if (_o_ == this)
            return;
        setMigrationId(_o_.getMigrationId());
        setSourceTerm(_o_.getSourceTerm());
        _Meta.assign(_o_._Meta);
        _unknown_ = _o_._unknown_;
    }

    private BActivateBucket(BActivateBucket _o_) {
        setMigrationId(_o_.getMigrationId());
        setSourceTerm(_o_.getSourceTerm());
        _Meta = new Zeze.Transaction.Collections.CollOne<>(3, _o_._Meta.getValue().copy(), Zeze.Builtin.Dbh2.BBucketMeta::new);
        _unknown_ = _o_._unknown_;
    }

    public BActivateBucket copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BActivateBucket copy() {
        return new BActivateBucket(this);
    }

    public static void swap(BActivateBucket _a_, BActivateBucket _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.BActivateBucket: {\n");
        _s_.append(_i1_).append("MigrationId=").append(getMigrationId()).append(",\n");
        _s_.append(_i1_).append("SourceTerm=").append(getSourceTerm()).append(",\n");
        _s_.append(_i1_).append("Meta=");
        _Meta.buildString(_s_, _l_ + 8);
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
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 3, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Meta.encode(_o_);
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
            _o_.ReadBean(_Meta, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(getMeta());
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BActivateBucket))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BActivateBucket)_o_;
        if (getMigrationId() != _b_.getMigrationId())
            return false;
        if (getSourceTerm() != _b_.getSourceTerm())
            return false;
        if (!_Meta.equals(_b_._Meta))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Meta.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Meta.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (getMigrationId() < 0)
            return true;
        if (getSourceTerm() < 0)
            return true;
        if (_Meta.negativeCheck())
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _MigrationId = _o_.ReadLong(_t_); return true;
        case 2: _SourceTerm = _o_.ReadLong(_t_); return true;
        case 3: _Meta.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setMigrationId(_r_.getLong(_pn_ + "MigrationId"));
        setSourceTerm(_r_.getLong(_pn_ + "SourceTerm"));
        _p_.add("Meta");
        _Meta.decodeResultSet(_p_, _r_);
        _p_.removeLast();
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "MigrationId", getMigrationId());
        _s_.appendLong(_pn_ + "SourceTerm", getSourceTerm());
        _p_.add("Meta");
        _Meta.encodeSQLStatement(_p_, _s_);
        _p_.removeLast();
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "MigrationId", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "SourceTerm", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Meta", "Zeze.Builtin.Dbh2.BBucketMeta", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = 2980618162062154829L;

    private long _MigrationId;
    private long _SourceTerm;
    private Zeze.Builtin.Dbh2.BBucketMeta.Data _Meta;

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

    public Zeze.Builtin.Dbh2.BBucketMeta.Data getMeta() {
        return _Meta;
    }

    public void setMeta(Zeze.Builtin.Dbh2.BBucketMeta.Data _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        _Meta = _v_;
    }

    public Data() {
        _Meta = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
    }

    public Data(long _MigrationId_, long _SourceTerm_, Zeze.Builtin.Dbh2.BBucketMeta.@Nullable Data _Meta_) {
        _MigrationId = _MigrationId_;
        _SourceTerm = _SourceTerm_;
        if (_Meta_ == null)
            _Meta_ = new Zeze.Builtin.Dbh2.BBucketMeta.Data();
        _Meta = _Meta_;
    }

    @Override
    public void reset() {
        _MigrationId = 0;
        _SourceTerm = 0;
        _Meta.reset();
    }

    @Override
    public Zeze.Builtin.Dbh2.BActivateBucket toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.BActivateBucket();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BActivateBucket)_o_);
    }

    public void assign(BActivateBucket _o_) {
        _MigrationId = _o_.getMigrationId();
        _SourceTerm = _o_.getSourceTerm();
        _Meta.assign(_o_._Meta.getValue());
    }

    public void assign(BActivateBucket.Data _o_) {
        if (_o_ == this)
            return;
        _MigrationId = _o_._MigrationId;
        _SourceTerm = _o_._SourceTerm;
        _Meta.assign(_o_._Meta);
    }

    @Override
    public BActivateBucket.Data copy() {
        var _c_ = new BActivateBucket.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BActivateBucket.Data _a_, BActivateBucket.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BActivateBucket.Data clone() {
        return (BActivateBucket.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.BActivateBucket: {\n");
        _s_.append(_i1_).append("MigrationId=").append(_MigrationId).append(",\n");
        _s_.append(_i1_).append("SourceTerm=").append(_SourceTerm).append(",\n");
        _s_.append(_i1_).append("Meta=");
        _Meta.buildString(_s_, _l_ + 8);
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
            int _a_ = _o_.WriteIndex;
            int _j_ = _o_.WriteTag(_i_, 3, ByteBuffer.BEAN);
            int _b_ = _o_.WriteIndex;
            _Meta.encode(_o_);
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
            _o_.ReadBean(_Meta, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            ByteBuffer.decodeEmptyBean(_Meta);
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BActivateBucket.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BActivateBucket.Data)_o_;
        if (_MigrationId != _b_._MigrationId)
            return false;
        if (_SourceTerm != _b_._SourceTerm)
            return false;
        if (!_Meta.equals(_b_._Meta))
            return false;
        return true;
    }
}
}
