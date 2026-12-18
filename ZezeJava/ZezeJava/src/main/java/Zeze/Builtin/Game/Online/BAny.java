// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnusedAssignment"})
public final class BAny extends Zeze.Transaction.Bean implements BAnyReadOnly {
    public static final long TYPEID = 5085416693215220301L;

    private final Zeze.Builtin.Game.Online.BAny.DynamicBean_Any _Any;

    public static final class DynamicBean_Any extends Zeze.Transaction.DynamicBean.Typed<DynamicBean_Any> {
        public DynamicBean_Any() {
            super(1);
        }

        private DynamicBean_Any(Zeze.Transaction.Bean value, long typeId) {
            super(1, value, typeId);
        }

        @Override
        protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value, long typeId) {
            return new DynamicBean_Any(value, typeId);
        }

        @Override
        public long toTypeId(Zeze.Transaction.Bean _b_) {
            return Zeze.Game.Online.getSpecialTypeIdFromBean(_b_);
        }

        @Override
        public Zeze.Transaction.Bean toBean(long _t_) {
            return Zeze.Game.Online.createBeanFromSpecialTypeId(_t_);
        }

        @Override
        protected Zeze.Transaction.DynamicBean createEmpty() {
            return new DynamicBean_Any();
        }
    }

    private transient @Nullable Object __zeze_map_key__;

    @Override
    public @Nullable Object mapKey() {
        return __zeze_map_key__;
    }

    @Override
    public void mapKey(Object _v_) {
        __zeze_map_key__ = _v_;
    }

    public Zeze.Builtin.Game.Online.BAny.DynamicBean_Any getAny() {
        return _Any;
    }

    @Override
    public Zeze.Transaction.DynamicBeanReadOnly getAnyReadOnly() {
        return _Any;
    }

    @SuppressWarnings("deprecation")
    public BAny() {
        _Any = new DynamicBean_Any();
    }

    @Override
    public void reset() {
        _Any.reset();
        _unknown_ = null;
    }

    public void assign(BAny _o_) {
        _Any.assign(_o_._Any);
        _unknown_ = _o_._unknown_;
    }

    @SuppressWarnings("deprecation")
    private BAny(BAny _o_) {
        _Any = _o_._Any.copyForField();
        _unknown_ = _o_._unknown_;
    }

    public BAny copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BAny copy() {
        return new BAny(this);
    }

    public static void swap(BAny _a_, BAny _b_) {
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
        _s_.append("Zeze.Builtin.Game.Online.BAny: {\n");
        _s_.append(_i1_).append("Any=");
        _Any.getBean().buildString(_s_, _l_ + 8);
        _s_.append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    private static int _PRE_ALLOC_SIZE_ = 16;

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_;
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_ = _s_;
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
            var _x_ = _Any;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 1, ByteBuffer.DYNAMIC);
                _x_.encode(_o_);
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
            _o_.ReadDynamic(_Any, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Any.reset();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BAny))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BAny)_o_;
        if (!_Any.equals(_b_._Any))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Any.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Any.initRootInfoWithRedo(_r_, this);
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 1: _Any.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonDynamic(_Any, _r_.getString(_pn_ + "Any"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "Any", Zeze.Serialize.Helper.encodeJson(_Any));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(1, "Any", "dynamic", "", ""));
        return _v_;
    }
}
