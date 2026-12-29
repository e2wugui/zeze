// auto-generated @formatter:off
package codecbench.zeze;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BAttribute extends Zeze.Transaction.Bean implements BAttributeReadOnly {
    public static final long TYPEID = -6402285475101947031L;

    public static final Zeze.Metadata.Schema.BeanDef SCHEMA = Zeze.Metadata.Schema.bean(BAttribute.class, TYPEID, BAttribute::new).data(Data.class, Data::new)
            .field(1, "type", "int")
            .field(2, "value", "long")
            .build();

    private int _type;
    private long _value;

    private static final java.lang.invoke.VarHandle vh_type;
    private static final java.lang.invoke.VarHandle vh_value;

    static {
        var _l_ = java.lang.invoke.MethodHandles.lookup();
        try {
            vh_type = _l_.findVarHandle(BAttribute.class, "_type", int.class);
            vh_value = _l_.findVarHandle(BAttribute.class, "_value", long.class);
        } catch (ReflectiveOperationException _e_) {
            throw Zeze.Util.Task.forceThrow(_e_);
        }
    }

    @Override
    public int getType() {
        if (!isManaged())
            return _type;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _type;
        var log = (Zeze.Transaction.Logs.LogInt)_t_.getLog(objectId() + 1);
        return log != null ? log.value : _type;
    }

    public void setType(int _v_) {
        if (!isManaged()) {
            _type = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogInt(this, 1, vh_type, _v_));
    }

    @Override
    public long getValue() {
        if (!isManaged())
            return _value;
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyRead(this);
        if (_t_ == null)
            return _value;
        var log = (Zeze.Transaction.Logs.LogLong)_t_.getLog(objectId() + 2);
        return log != null ? log.value : _value;
    }

    public void setValue(long _v_) {
        if (!isManaged()) {
            _value = _v_;
            return;
        }
        var _t_ = Zeze.Transaction.Transaction.getCurrentVerifyWrite(this);
        _t_.putLog(new Zeze.Transaction.Logs.LogLong(this, 2, vh_value, _v_));
    }

    public BAttribute() {
    }

    public BAttribute(int _type_, long _value_) {
        _type = _type_;
        _value = _value_;
    }

    @Override
    public void reset() {
        setType(0);
        setValue(0);
        _unknown_ = null;
    }

    @Override
    public codecbench.zeze.BAttribute.Data toData() {
        var _d_ = new codecbench.zeze.BAttribute.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((codecbench.zeze.BAttribute.Data)_o_);
    }

    public void assign(BAttribute.Data _o_) {
        setType(_o_._type);
        setValue(_o_._value);
        _unknown_ = null;
    }

    public void assign(BAttribute _o_) {
        if (_o_ == this)
            return;
        setType(_o_.getType());
        setValue(_o_.getValue());
        _unknown_ = _o_._unknown_;
    }

    public BAttribute copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAttribute copy() {
        var _c_ = new BAttribute();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAttribute _a_, BAttribute _b_) {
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
        _s_.append("codecbench.zeze.BAttribute: {\n");
        _s_.append(_i1_).append("type=").append(getType()).append(",\n");
        _s_.append(_i1_).append("value=").append(getValue()).append('\n');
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
            int _x_ = getType();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = getValue();
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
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
            setType(_o_.ReadInt(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setType(0);
        if (_i_ == 2) {
            setValue(_o_.ReadLong(_t_));
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            setValue(0);
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAttribute))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAttribute)_o_;
        if (getType() != _b_.getType())
            return false;
        if (getValue() != _b_.getValue())
            return false;
        return true;
    }

    @Override
    public boolean negativeCheck() {
        if (getType() < 0)
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _type = _o_.ReadInt(_t_); return true;
        case 2: _value = _o_.ReadLong(_t_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        setType(_r_.getInt(_pn_ + "type"));
        setValue(_r_.getLong(_pn_ + "value"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Serialize.Helper.parentsToName(_p_);
        _s_.appendInt(_pn_ + "type", getType());
        _s_.appendLong(_pn_ + "value", getValue());
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "type", "int", "", ""));
        _v_.add(new Zeze.Transaction.VariableMeta(2, "value", "long", "", ""));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -6402285475101947031L;

    private int _type;
    private long _value;

    public int getType() {
        return _type;
    }

    public void setType(int _v_) {
        _type = _v_;
    }

    public long getValue() {
        return _value;
    }

    public void setValue(long _v_) {
        _value = _v_;
    }

    public Data() {
    }

    public Data(int _type_, long _value_) {
        _type = _type_;
        _value = _value_;
    }

    @Override
    public void reset() {
        _type = 0;
        _value = 0;
    }

    @Override
    public codecbench.zeze.BAttribute toBean() {
        var _b_ = new codecbench.zeze.BAttribute();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BAttribute)_o_);
    }

    public void assign(BAttribute _o_) {
        _type = _o_.getType();
        _value = _o_.getValue();
    }

    public void assign(BAttribute.Data _o_) {
        if (_o_ == this)
            return;
        _type = _o_._type;
        _value = _o_._value;
    }

    @Override
    public BAttribute.Data copy() {
        var _c_ = new BAttribute.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BAttribute.Data _a_, BAttribute.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BAttribute.Data clone() {
        return (BAttribute.Data)super.clone();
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
        _s_.append("codecbench.zeze.BAttribute: {\n");
        _s_.append(_i1_).append("type=").append(_type).append(",\n");
        _s_.append(_i1_).append("value=").append(_value).append('\n');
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
            int _x_ = _type;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.INTEGER);
                _o_.WriteInt(_x_);
            }
        }
        {
            long _x_ = _value;
            if (_x_ != 0) {
                _i_ = _o_.WriteTag(_i_, 2, ByteBuffer.INTEGER);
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
            _type = _o_.ReadInt(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _type = 0;
        if (_i_ == 2) {
            _value = _o_.ReadLong(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _value = 0;
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAttribute.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAttribute.Data)_o_;
        if (_type != _b_._type)
            return false;
        if (_value != _b_._value)
            return false;
        return true;
    }
}
}
