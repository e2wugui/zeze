// auto-generated @formatter:off
package demo.Module1;

import org.jspecify.annotations.Nullable;

public final class SimpleFamily extends Zeze.Transaction.DynamicBean.Typed<SimpleFamily> {
    public static final long TYPEID_demo_Module1_BSimple = 4513771153805810055L;

    public SimpleFamily() {
        this(0);
    }

    public SimpleFamily(int variableId) {
        super(variableId);
    }

    private SimpleFamily(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new SimpleFamily(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 4513771153805810055L)
            return 4513771153805810055L; // demo.Module1.BSimple
        throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.SimpleFamily:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 4513771153805810055L)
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
            if (_typeId_ == 4513771153805810055L)
                return 4513771153805810055L; // demo.Module1.BSimple
            throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Module1.SimpleFamily:" + _typeId_);
        }

        @Override
        protected Zeze.Transaction.@Nullable Data toData(long _t_) {
            if (_t_ == 4513771153805810055L)
                return new demo.Module1.BSimple.Data();
            return null;
        }

        @Override
        public SimpleFamily toBean() {
            var bean = new SimpleFamily();
            bean.assign(this);
            return bean;
        }
    }
}
