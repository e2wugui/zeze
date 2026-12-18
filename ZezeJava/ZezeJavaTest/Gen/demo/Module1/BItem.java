// auto-generated @formatter:off
package demo.Module1;

import Zeze.Serialize.ByteBuffer;
import Zeze.Serialize.IByteBuffer;
import org.jspecify.annotations.Nullable;

@SuppressWarnings({"EqualsAndHashcode", "ConstantConditions", "ConstantValue", "RedundantIfStatement", "RedundantSuppression", "SuspiciousNameCombination", "SwitchStatementWithTooFewBranches", "UnnecessarilyQualifiedInnerClassAccess", "UnusedAssignment"})
public final class BItem extends Zeze.Transaction.Bean implements BItemReadOnly {
    public static final long TYPEID = -1770669781233931946L;

    private final demo.Module1.BItem.DynamicBean_Subclass _Subclass;

    public static final long DynamicTypeId_Subclass_demo_Bean1 = 1L;

    public static final long DynamicTypeId_Subclass_demo_Module1_BSimple = 2L;

    public static final long DynamicTypeId_Subclass_demo_Module1_BFood = 3L;

    public static final class DynamicBean_Subclass extends Zeze.Transaction.DynamicBean.Typed<DynamicBean_Subclass> {
        public DynamicBean_Subclass() {
            super(14);
        }

        private DynamicBean_Subclass(Zeze.Transaction.Bean value, long typeId) {
            super(14, value, typeId);
        }

        @Override
        protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value, long typeId) {
            return new DynamicBean_Subclass(value, typeId);
        }

        @Override
        public long toTypeId(Zeze.Transaction.Bean _b_) {
            var _t_ = _b_.typeId();
            if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)
                return Zeze.Transaction.EmptyBean.TYPEID;
            if (_t_ == -410057899348847631L)
                return 1L; // demo.Bean1
            if (_t_ == 4513771153805810055L)
                return 2L; // demo.Module1.BSimple
            if (_t_ == -3820308016141122965L)
                return 3L; // demo.Module1.BFood
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.BItem:Subclass:" + _t_);
        }

        @Override
        public Zeze.Transaction.@Nullable Bean toBean(long _t_) {
            if (_t_ == 1L)
                return new demo.Bean1();
            if (_t_ == 2L)
                return new demo.Module1.BSimple();
            if (_t_ == 3L)
                return new demo.Module1.BFood();
            if (_t_ == Zeze.Transaction.EmptyBean.TYPEID)
                return new Zeze.Transaction.EmptyBean();
            return null;
        }

        @Override
        protected Zeze.Transaction.DynamicBean createEmpty() {
            return new DynamicBean_Subclass();
        }

        @Override
        public Data.DynamicData_Subclass toData() {
            var _d_ = new Data.DynamicData_Subclass();
            _d_.assign(this);
            return _d_;
        }
    }

    public demo.Module1.BItem.DynamicBean_Subclass getSubclass() {
        return _Subclass;
    }

    public demo.Bean1 getSubclass_demo_Bean1() {
        return (demo.Bean1)_Subclass.getBean();
    }

    public void setSubclass(demo.Bean1 _v_) {
        _Subclass.setBean(_v_);
    }

    public demo.Module1.BSimple getSubclass_demo_Module1_BSimple() {
        return (demo.Module1.BSimple)_Subclass.getBean();
    }

    public void setSubclass(demo.Module1.BSimple _v_) {
        _Subclass.setBean(_v_);
    }

    public demo.Module1.BFood getSubclass_demo_Module1_BFood() {
        return (demo.Module1.BFood)_Subclass.getBean();
    }

    public void setSubclass(demo.Module1.BFood _v_) {
        _Subclass.setBean(_v_);
    }

    @Override
    public Zeze.Transaction.DynamicBeanReadOnly getSubclassReadOnly() {
        return _Subclass;
    }

    @Override
    public demo.Bean1ReadOnly getSubclass_demo_Bean1ReadOnly() {
        return (demo.Bean1)_Subclass.getBean();
    }

    @Override
    public demo.Module1.BSimpleReadOnly getSubclass_demo_Module1_BSimpleReadOnly() {
        return (demo.Module1.BSimple)_Subclass.getBean();
    }

    @Override
    public demo.Module1.BFoodReadOnly getSubclass_demo_Module1_BFoodReadOnly() {
        return (demo.Module1.BFood)_Subclass.getBean();
    }

    @SuppressWarnings("deprecation")
    public BItem() {
        _Subclass = new DynamicBean_Subclass();
    }

    @Override
    public void reset() {
        _Subclass.reset();
        _unknown_ = null;
    }

    @Override
    public demo.Module1.BItem.Data toData() {
        var _d_ = new demo.Module1.BItem.Data();
        _d_.assign(this);
        return _d_;
    }

    @Override
    public void assign(Zeze.Transaction.Data _o_) {
        assign((demo.Module1.BItem.Data)_o_);
    }

    public void assign(BItem.Data _o_) {
        _Subclass.assign(_o_._Subclass);
        _unknown_ = null;
    }

    public void assign(BItem _o_) {
        _Subclass.assign(_o_._Subclass);
        _unknown_ = _o_._unknown_;
    }

    @SuppressWarnings("deprecation")
    private BItem(BItem _o_) {
        _Subclass = _o_._Subclass.copyForField();
        _unknown_ = _o_._unknown_;
    }

    public BItem copyIfManaged() {
        return isManaged() ? copy() : this;
    }

    @Override
    public BItem copy() {
        return new BItem(this);
    }

    public static void swap(BItem _a_, BItem _b_) {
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
        _s_.append("demo.Module1.BItem: {\n");
        _s_.append(_i1_).append("Subclass=");
        _Subclass.getBean().buildString(_s_, _l_ + 8);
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
        while (_ui_ < 14) {
            _i_ = _o_.writeUnknownField(_i_, _ui_, _u_);
            _ui_ = _u_.readUnknownIndex();
        }
        {
            var _x_ = _Subclass;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 14, ByteBuffer.DYNAMIC);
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
        while ((_t_ & 0xff) > 1 && _i_ < 14) {
            _u_ = _o_.readUnknownField(_i_, _t_, _u_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
        if (_i_ == 14) {
            _o_.ReadDynamic(_Subclass, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Subclass.reset();
        //noinspection ConstantValue
        _unknown_ = _o_.readAllUnknownFields(_i_, _t_, _u_);
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItem))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItem)_o_;
        if (!_Subclass.equals(_b_._Subclass))
            return false;
        return true;
    }

    @Override
    protected void initChildrenRootInfo(Zeze.Transaction.Record.RootInfo _r_) {
        _Subclass.initRootInfo(_r_, this);
    }

    @Override
    protected void initChildrenRootInfoWithRedo(Zeze.Transaction.Record.RootInfo _r_) {
        _Subclass.initRootInfoWithRedo(_r_, this);
    }

    @Override
    public boolean negativeCheck() {
        if (_Subclass.negativeCheck())
            return true;
        return false;
    }

    @Override
    protected boolean applyDeltaField(int _i_, int _t_, IByteBuffer _o_) {
        switch (_i_) {
        case 14: _Subclass.applyDelta(_t_, _o_); return true;
        default: return super.applyDeltaField(_i_, _t_, _o_);
        }
    }

    @Override
    public void decodeResultSet(java.util.ArrayList<String> _p_, java.sql.ResultSet _r_) throws java.sql.SQLException {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        Zeze.Serialize.Helper.decodeJsonDynamic(_Subclass, _r_.getString(_pn_ + "Subclass"));
    }

    @Override
    public void encodeSQLStatement(java.util.ArrayList<String> _p_, Zeze.Serialize.SQLStatement _s_) {
        var _pn_ = Zeze.Transaction.Bean.parentsToName(_p_);
        _s_.appendString(_pn_ + "Subclass", Zeze.Serialize.Helper.encodeJson(_Subclass));
    }

    @Override
    public java.util.ArrayList<Zeze.Transaction.VariableMeta> variables() {
        var _v_ = super.variables();
        _v_.add(new Zeze.Transaction.VariableMeta(14, "Subclass", "dynamic", "", "demo.Bean1,demo.Module1.BSimple,demo.Module1.BFood"));
        return _v_;
    }

@SuppressWarnings("ForLoopReplaceableByForEach")
public static final class Data extends Zeze.Transaction.Data {
    public static final long TYPEID = -1770669781233931946L;

    private final DynamicData_Subclass _Subclass;

    public static final class DynamicData_Subclass extends Zeze.Transaction.DynamicData.Typed<DynamicData_Subclass> {
        public static final long DynamicTypeId_Subclass_demo_Bean1 = 1L;
        public static final long DynamicTypeId_Subclass_demo_Module1_BSimple = 2L;
        public static final long DynamicTypeId_Subclass_demo_Module1_BFood = 3L;

        @Override
        public long toTypeId(Zeze.Transaction.Data _d_) {
            var _typeId_ = _d_.typeId();
            if (_typeId_ == Zeze.Transaction.EmptyBean.Data.TYPEID)
                return Zeze.Transaction.EmptyBean.Data.TYPEID;
            if (_typeId_ == -410057899348847631L)
                return 1L; // demo.Bean1
            if (_typeId_ == 4513771153805810055L)
                return 2L; // demo.Module1.BSimple
            if (_typeId_ == -3820308016141122965L)
                return 3L; // demo.Module1.BFood
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.BItem:Subclass:" + _typeId_);
        }

        @Override
        public Zeze.Transaction.@Nullable Data toData(long _t_) {
            if (_t_ == 1L)
                return new demo.Bean1.Data();
            if (_t_ == 2L)
                return new demo.Module1.BSimple.Data();
            if (_t_ == 3L)
                return new demo.Module1.BFood.Data();
            if (_t_ == Zeze.Transaction.EmptyBean.Data.TYPEID)
                return Zeze.Transaction.EmptyBean.Data.instance;
            return null;
        }

        @Override
        public demo.Module1.BItem.DynamicBean_Subclass toBean() {
            var _b_ = new demo.Module1.BItem.DynamicBean_Subclass();
            _b_.assign(this);
            return _b_;
        }
    }

    public DynamicData_Subclass getSubclass() {
        return _Subclass;
    }

    public demo.Bean1.Data getSubclass_demo_Bean1() {
        return (demo.Bean1.Data)_Subclass.getData();
    }

    public void setSubclass(demo.Bean1.Data _v_) {
        _Subclass.setData(_v_);
    }

    public demo.Module1.BSimple.Data getSubclass_demo_Module1_BSimple() {
        return (demo.Module1.BSimple.Data)_Subclass.getData();
    }

    public void setSubclass(demo.Module1.BSimple.Data _v_) {
        _Subclass.setData(_v_);
    }

    public demo.Module1.BFood.Data getSubclass_demo_Module1_BFood() {
        return (demo.Module1.BFood.Data)_Subclass.getData();
    }

    public void setSubclass(demo.Module1.BFood.Data _v_) {
        _Subclass.setData(_v_);
    }

    @SuppressWarnings("deprecation")
    public Data() {
        _Subclass = new DynamicData_Subclass();
    }

    @SuppressWarnings("deprecation")
    public Data(@Nullable DynamicData_Subclass _Subclass_) {
        if (_Subclass_ == null)
            _Subclass_ = new DynamicData_Subclass();
        _Subclass = _Subclass_;
    }

    @Override
    public void reset() {
        _Subclass.reset();
    }

    @Override
    public demo.Module1.BItem toBean() {
        var _b_ = new demo.Module1.BItem();
        _b_.assign(this);
        return _b_;
    }

    @Override
    public void assign(Zeze.Transaction.Bean _o_) {
        assign((BItem)_o_);
    }

    public void assign(BItem _o_) {
        _Subclass.assign(_o_._Subclass);
    }

    public void assign(BItem.Data _o_) {
        _Subclass.assign(_o_._Subclass);
    }

    @Override
    public BItem.Data copy() {
        var _c_ = new BItem.Data();
        _c_.assign(this);
        return _c_;
    }

    public static void swap(BItem.Data _a_, BItem.Data _b_) {
        var _s_ = _a_.copy();
        _a_.assign(_b_);
        _b_.assign(_s_);
    }

    @Override
    public long typeId() {
        return TYPEID;
    }

    @Override
    public BItem.Data clone() {
        return (BItem.Data)super.clone();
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
        _s_.append("demo.Module1.BItem: {\n");
        _s_.append(_i1_).append("Subclass=");
        _Subclass.getData().buildString(_s_, _l_ + 8);
        _s_.append('\n');
        _s_.append(Zeze.Util.Str.indent(_l_)).append('}');
    }

    @Override
    public int preAllocSize() {
        return _PRE_ALLOC_SIZE_;
    }

    @Override
    public void preAllocSize(int _s_) {
        _PRE_ALLOC_SIZE_ = _s_;
    }

    @Override
    public void encode(ByteBuffer _o_) {
        int _i_ = 0;
        {
            var _x_ = _Subclass;
            if (!_x_.isEmpty()) {
                _i_ = _o_.WriteTag(_i_, 14, ByteBuffer.DYNAMIC);
                _x_.encode(_o_);
            }
        }
        _o_.WriteByte(0);
    }

    @Override
    public void decode(IByteBuffer _o_) {
        int _t_ = _o_.ReadByte();
        int _i_ = _o_.ReadTagSize(_t_);
        while ((_t_ & 0xff) > 1 && _i_ < 14) {
            _o_.SkipUnknownField(_t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
        if (_i_ == 14) {
            _o_.ReadDynamic(_Subclass, _t_);
            _i_ += _o_.ReadTagSize(_t_ = _o_.ReadByte());
        } else
            _Subclass.reset();
        while (_t_ != 0) {
            _o_.SkipUnknownField(_t_);
            _o_.ReadTagSize(_t_ = _o_.ReadByte());
        }
    }

    @Override
    public boolean equals(@Nullable Object _o_) {
        if (_o_ == this)
            return true;
        if (!(_o_ instanceof BItem.Data))
            return false;
        //noinspection PatternVariableCanBeUsed
        var _b_ = (BItem.Data)_o_;
        if (!_Subclass.equals(_b_._Subclass))
            return false;
        return true;
    }
}
}
