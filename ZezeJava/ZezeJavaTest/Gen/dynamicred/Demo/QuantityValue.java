// auto-generated @formatter:off
package dynamicred.Demo;

import org.jspecify.annotations.Nullable;

public final class QuantityValue extends Zeze.Transaction.DynamicBean.Typed<QuantityValue> {
    public static final long TYPEID_dynamicred_Demo_Quantity = 7L;

    public QuantityValue() {
        this(0);
    }

    public QuantityValue(int variableId) {
        super(variableId);
    }

    private QuantityValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new QuantityValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 4144526925789372221L)
            return 7L; // dynamicred.Demo.Quantity
        throw new UnsupportedOperationException("Unknown Bean! dynamic@dynamicred.Demo.QuantityValue:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 7L)
            return new dynamicred.Demo.Quantity();
        return null;
    }
}
