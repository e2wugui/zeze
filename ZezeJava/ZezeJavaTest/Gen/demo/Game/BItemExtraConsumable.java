// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BItemExtraConsumable extends Zeze.Transaction.Bean implements BItemExtraConsumableReadOnly {
    public static final long TYPEID = 2950450135948092824L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BItemExtraConsumable.class, TYPEID, BItemExtraConsumable::new)
            .field(1, "ExpireMs", "long")
            .field(2, "StackLimit", "int")
            .field(3, "BatchTag", "string")
            .build();

    private long _ExpireMs;
    private int _StackLimit;
    private String _BatchTag;

    private static final java.lang.invoke.VarHandle vh_ExpireMs;
    private static final java.lang.invoke.VarHandle vh_StackLimit;
    private static final java.lang.invoke.VarHandle vh_BatchTag;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_ExpireMs = _l_.findVarHandle(BItemExtraConsumable.class, "_ExpireMs", long.class);
            vh_StackLimit = _l_.findVarHandle(BItemExtraConsumable.class, "_StackLimit", int.class);
            vh_BatchTag = _l_.findVarHandle(BItemExtraConsumable.class, "_BatchTag", String.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public long getExpireMs() {
        if (!isManaged())
            return _ExpireMs;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _ExpireMs;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _ExpireMs;
    }

    public void setExpireMs(long _v_) {
        if (!isManaged()) {
            _ExpireMs = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 1, vh_ExpireMs, _v_));
    }

    @Override
    public int getStackLimit() {
        if (!isManaged())
            return _StackLimit;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _StackLimit;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _StackLimit;
    }

    public void setStackLimit(int _v_) {
        if (!isManaged()) {
            _StackLimit = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_StackLimit, _v_));
    }

    @Override
    public String getBatchTag() {
        if (!isManaged())
            return _BatchTag;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _BatchTag;
        var log = (Zeze.Transaction.Logs.LogString)_t_.getLog(objectId() + 3);
        return log != null ? log.stringValue() : _BatchTag;
    }

    public void setBatchTag(String _v_) {
        if (_v_ == null)
            throw new IllegalArgumentException();
        if (!isManaged()) {
            _BatchTag = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogString(this, 3, vh_BatchTag, _v_));
    }

    public BItemExtraConsumable() {
        _BatchTag = "";
    }

    public BItemExtraConsumable(long _ExpireMs_, int _StackLimit_, @Nullable String _BatchTag_) {
        _ExpireMs = _ExpireMs_;
        _StackLimit = _StackLimit_;
        if (_BatchTag_ == null)
            _BatchTag_ = "";
        _BatchTag = _BatchTag_;
    }

    @Override
    public void reset() {
        setExpireMs(0);
        setStackLimit(0);
        setBatchTag("");
        _unknown_ = null;
    }

    public void assign(BItemExtraConsumable _o_) {
        if (_o_ == this)
            return;
        setExpireMs(_o_.getExpireMs());
        setStackLimit(_o_.getStackLimit());
        setBatchTag(_o_.getBatchTag());
        _unknown_ = _o_._unknown_;
    }

    public BItemExtraConsumable copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BItemExtraConsumable copy() {
        var _c_ = new BItemExtraConsumable();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BItemExtraConsumable _a_, BItemExtraConsumable _b_) {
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
        _s_.append("demo.Game.BItemExtraConsumable: {\n");
        _s_.append(_i1_).append("ExpireMs=").append(getExpireMs()).append(",\n");
        _s_.append(_i1_).append("StackLimit=").append(getStackLimit()).append(",\n");
        _s_.append(_i1_).append("BatchTag=").append(getBatchTag()).append('\n');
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
            long _x_ = getExpireMs();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteLong(_x_);
            }
        }
        {
            int _x_ = getStackLimit();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            String _x_ = getBatchTag();
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.BYTES);
                _o_.WriteString(_x_);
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
            setExpireMs(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setExpireMs(0);
        if (_i_ == 2) {
            setStackLimit(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setStackLimit(0);
        if (_i_ == 3) {
            setBatchTag(_o_.ReadString(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setBatchTag("");
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItemExtraConsumable))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItemExtraConsumable)_o_;
        if (getExpireMs() != _b_.getExpireMs())
            return false;
        if (getStackLimit() != _b_.getStackLimit())
            return false;
        if (!getBatchTag().equals(_b_.getBatchTag()))
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getExpireMs() < 0)
            return true;
        if (getStackLimit() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _ExpireMs = _o_.ReadLong(_t_); return true;
        case 2: _StackLimit = _o_.ReadInt(_t_); return true;
        case 3: _BatchTag = _o_.ReadString(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setExpireMs(_r_.getLong(_pn_ + "ExpireMs"));
        setStackLimit(_r_.getInt(_pn_ + "StackLimit"));
        setBatchTag(_r_.getString(_pn_ + "BatchTag"));
        if (getBatchTag() == null)
            setBatchTag("");
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendLong(_pn_ + "ExpireMs", getExpireMs());
        _s_.appendInt(_pn_ + "StackLimit", getStackLimit());
        _s_.appendString(_pn_ + "BatchTag", getBatchTag());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "ExpireMs", "long", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "StackLimit", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "BatchTag", "string", "", ""));
        return _v_;
    }
}
