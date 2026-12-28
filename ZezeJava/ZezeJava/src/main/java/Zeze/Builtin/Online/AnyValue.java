// auto-generated @formatter:off
package Zeze.Builtin.Online;

public final class AnyValue extends Zeze.Transaction.DynamicBean.Typed<AnyValue> {
    public AnyValue() {
        this(0);
    }

    public AnyValue(int variableId) {
        super(variableId);
    }

    private AnyValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new AnyValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Arch.Online.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Arch.Online.createBeanFromSpecialTypeId(_t_);
    }
}
