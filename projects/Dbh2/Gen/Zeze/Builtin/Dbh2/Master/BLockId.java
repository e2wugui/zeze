// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BLockId extends Zeze.Transaction.Bean implements BLockIdReadOnly {
    public static final long TYPEID = -4700617732253302744L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BLockId.class, TYPEID, BLockId::new).data(Data.class, Data::new)
            .field(1, "LockId", "long")
            .build();

    private long _LockId;

    private static final java.lang.invoke.VarHandle vh_LockId;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_LockId = _l_.findVarHandle(BLockId.class, "_LockId", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getLockId() {
        if (!isManaged())
            return _LockId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _LockId;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _LockId;
    }

    public void setLockId(long _v_) {
        if (!isManaged()) {
            _LockId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_LockId, _v_));
    }

    public BLockId() {
    }

    public BLockId(long _LockId_) {
        _LockId = _LockId_;
    }

    @Override
    public void reset() {
        setLockId(0);
        _unknown_ = null;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BLockId.Data toData() {
        var _d_ = new Zeze.Builtin.Dbh2.Master.BLockId.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((Zeze.Builtin.Dbh2.Master.BLockId.Data)_o_);
    }

    public void assign(BLockId.Data _o_) {
        setLockId(_o_._LockId);
        _unknown_ = null;
    }

    public void assign(BLockId _o_) {
        if (_o_ == this)
            return;
        setLockId(_o_.getLockId());
        _unknown_ = _o_._unknown_;
    }

    public BLockId copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BLockId copy() {
        var _c_ = new BLockId();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLockId _a_, BLockId _b_) {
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BLockId: {\n");
        _s_.append(_i1_).append("LockId=").append(getLockId()).append('\n');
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
            long _x_ = getLockId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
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
            setLockId(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setLockId(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLockId))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLockId)_o_;
        if (getLockId() != _b_.getLockId())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getLockId() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _LockId = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setLockId(_r_.getLong(_pn_ + "LockId"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "LockId", getLockId());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "LockId", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -4700617732253302744L;

    private long _LockId;

    public long getLockId() {
        return _LockId;
    }

    public void setLockId(long _v_) {
        _LockId = _v_;
    }

    public Data() {
    }

    public Data(long _LockId_) {
        _LockId = _LockId_;
    }

    @Override
    public void reset() {
        _LockId = 0;
    }

    @Override
    public Zeze.Builtin.Dbh2.Master.BLockId toBean() {
        var _b_ = new Zeze.Builtin.Dbh2.Master.BLockId();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BLockId)_o_);
    }

    public void assign(BLockId _o_) {
        _LockId = _o_.getLockId();
    }

    public void assign(BLockId.Data _o_) {
        if (_o_ == this)
            return;
        _LockId = _o_._LockId;
    }

    @Override
    public BLockId.Data copy() {
        var _c_ = new BLockId.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BLockId.Data _a_, BLockId.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BLockId.Data clone() {
        return (BLockId.Data)super.clone();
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
        _s_.append("Zeze.Builtin.Dbh2.Master.BLockId: {\n");
        _s_.append(_i1_).append("LockId=").append(_LockId).append('\n');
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
            long _x_ = _LockId;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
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
            _LockId = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _LockId = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BLockId.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BLockId.Data)_o_;
        if (_LockId != _b_._LockId)
            return false;
        return true;
    }
}
}
