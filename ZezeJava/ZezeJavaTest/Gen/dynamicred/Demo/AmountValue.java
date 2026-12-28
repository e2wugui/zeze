// auto-generated @formatter:off
package dynamicred.Demo;

import org.jspecify.annotations.Nullable;

public final class AmountValue extends Zeze.Transaction.DynamicBean.Typed<AmountValue> {
    public static final long TYPEID_dynamicred_Demo_Amount = 7L;

    public AmountValue() {
        this(0);
    }

    public AmountValue(int variableId) {
        super(variableId);
    }

    private AmountValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new AmountValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 5587247785002748608L)
            return 7L; // dynamicred.Demo.Amount
        throw new UnsupportedOperationException("Unknown Bean! dynamic@dynamicred.Demo.AmountValue:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 7L)
            return new dynamicred.Demo.Amount();
        return null;
    }
}
