// auto-generated @formatter:off
package demo.Game;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAffix extends Zeze.Transaction.Bean implements BAffixReadOnly {
    public static final long TYPEID = -6453014893534344136L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAffix.class, TYPEID, BAffix::new)
            .field(1, "AttrId", "int")
            .field(2, "Value", "int")
            .field(3, "Tier", "int")
            .build();

    private int _AttrId;
    private int _Value;
    private int _Tier;

    private static final java.lang.invoke.VarHandle vh_AttrId;
    private static final java.lang.invoke.VarHandle vh_Value;
    private static final java.lang.invoke.VarHandle vh_Tier;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_AttrId = _l_.findVarHandle(BAffix.class, "_AttrId", int.class);
            vh_Value = _l_.findVarHandle(BAffix.class, "_Value", int.class);
            vh_Tier = _l_.findVarHandle(BAffix.class, "_Tier", int.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getAttrId() {
        if (!isManaged())
            return _AttrId;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _AttrId;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _AttrId;
    }

    public void setAttrId(int _v_) {
        if (!isManaged()) {
            _AttrId = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_AttrId, _v_));
    }

    @Override
    public int getValue() {
        if (!isManaged())
            return _Value;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Value;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _Value;
    }

    public void setValue(int _v_) {
        if (!isManaged()) {
            _Value = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 2, vh_Value, _v_));
    }

    @Override
    public int getTier() {
        if (!isManaged())
            return _Tier;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _Tier;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 3);
        return log != null ? log.value : _Tier;
    }

    public void setTier(int _v_) {
        if (!isManaged()) {
            _Tier = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 3, vh_Tier, _v_));
    }

    public BAffix() {
    }

    public BAffix(int _AttrId_, int _Value_, int _Tier_) {
        _AttrId = _AttrId_;
        _Value = _Value_;
        _Tier = _Tier_;
    }

    @Override
    public void reset() {
        setAttrId(0);
        setValue(0);
        setTier(0);
        _unknown_ = null;
    }

    public void assign(BAffix _o_) {
        if (_o_ == this)
            return;
        setAttrId(_o_.getAttrId());
        setValue(_o_.getValue());
        setTier(_o_.getTier());
        _unknown_ = _o_._unknown_;
    }

    public BAffix copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAffix copy() {
        var _c_ = new BAffix();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAffix _a_, BAffix _b_) {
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
        _s_.append("demo.Game.BAffix: {\n");
        _s_.append(_i1_).append("AttrId=").append(getAttrId()).append(",\n");
        _s_.append(_i1_).append("Value=").append(getValue()).append(",\n");
        _s_.append(_i1_).append("Tier=").append(getTier()).append('\n');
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
            int _x_ = getAttrId();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getValue();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            int _x_ = getTier();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 3, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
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
            setAttrId(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setAttrId(0);
        if (_i_ == 2) {
            setValue(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setValue(0);
        if (_i_ == 3) {
            setTier(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setTier(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAffix))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAffix)_o_;
        if (getAttrId() != _b_.getAttrId())
            return false;
        if (getValue() != _b_.getValue())
            return false;
        if (getTier() != _b_.getTier())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getAttrId() < 0)
            return true;
        if (getValue() < 0)
            return true;
        if (getTier() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _AttrId = _o_.ReadInt(_t_); return true;
        case 2: _Value = _o_.ReadInt(_t_); return true;
        case 3: _Tier = _o_.ReadInt(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setAttrId(_r_.getInt(_pn_ + "AttrId"));
        setValue(_r_.getInt(_pn_ + "Value"));
        setTier(_r_.getInt(_pn_ + "Tier"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "AttrId", getAttrId());
        _s_.appendInt(_pn_ + "Value", getValue());
        _s_.appendInt(_pn_ + "Tier", getTier());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "AttrId", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "Value", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(3, "Tier", "int", "", ""));
        return _v_;
    }
}
