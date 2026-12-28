// auto-generated @formatter:off
package demo.Module1;

import org.jspecify.annotations.Nullable;

public final class FoodSubclass extends Zeze.Transaction.DynamicBean.Typed<FoodSubclass> {
    public static final long TYPEID_demo_Bean1 = 1L;
    public static final long TYPEID_demo_Module1_BSimple = 2L;

    public FoodSubclass() {
        this(0);
    }

    public FoodSubclass(int variableId) {
        super(variableId);
    }

    private FoodSubclass(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new FoodSubclass(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == -410057899348847631L)
            return 1L; // demo.Bean1
        if (_t_ == 4513771153805810055L)
            return 2L; // demo.Module1.BSimple
        throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.FoodSubclass:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 1L)
            return new demo.Bean1();
        if (_t_ == 2L)
            return new demo.Module1.BSimple();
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
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.FoodSubclass:" + _typeId_);
        }

        @Override
        protected Zeze.Transaction.@Nullable Data toData(long _t_) {
            if (_t_ == 1L)
                return new demo.Bean1.Data();
            if (_t_ == 2L)
                return new demo.Module1.BSimple.Data();
            return null;
        }

        @Override
        public FoodSubclass toBean() {
            var bean = new FoodSubclass();
            bean.assign(this);
            return bean;
        }
    }
}
