// auto-generated @formatter:off
package demo.Module1;

import org.jspecify.annotations.Nullable;

public final class ValuePayload extends Zeze.Transaction.DynamicBean.Typed<ValuePayload> {
    public static final long TYPEID_demo_Bean1 = 1L;
    public static final long TYPEID_demo_Module1_BSimple = 2L;
    public static final long TYPEID_demo_Module1_BItem = 3L;

    public ValuePayload() {
        this(0);
    }

    public ValuePayload(int variableId) {
        super(variableId);
    }

    private ValuePayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new ValuePayload(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == -410057899348847631L)
            return 1L; // demo.Bean1
        if (_t_ == 4513771153805810055L)
            return 2L; // demo.Module1.BSimple
        if (_t_ == -1770669781233931946L)
            return 3L; // demo.Module1.BItem
        throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.ValuePayload:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 1L)
            return new demo.Bean1();
        if (_t_ == 2L)
            return new demo.Module1.BSimple();
        if (_t_ == 3L)
            return new demo.Module1.BItem();
        return null;
    }

    @Override
    public Data toData() {
        var data = new Data();
        data.assign(this);
        return data;
    }

    public static final class Data extends Zeze.Transaction.DynamicData.Typed<Data> {
        @Override
        protected long toTypeId(Zeze.Transaction.Data _d_) {
            var _typeId_ = _d_.typeId();
            if (_typeId_ == -410057899348847631L)
                return 1L; // demo.Bean1
            if (_typeId_ == 4513771153805810055L)
                return 2L; // demo.Module1.BSimple
            if (_typeId_ == -1770669781233931946L)
                return 3L; // demo.Module1.BItem
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.ValuePayload:" + _typeId_);
        }

        @Override
        protected Zeze.Transaction.@Nullable Data toData(long _t_) {
            if (_t_ == 1L)
                return new demo.Bean1.Data();
            if (_t_ == 2L)
                return new demo.Module1.BSimple.Data();
            if (_t_ == 3L)
                return new demo.Module1.BItem.Data();
            return null;
        }

        @Override
        public ValuePayload toBean() {
            var bean = new ValuePayload();
            bean.assign(this);
            return bean;
        }
    }
}
