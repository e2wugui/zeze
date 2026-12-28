// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

public final class LinkedMapValue extends Zeze.Transaction.DynamicBean.Typed<LinkedMapValue> {
    public LinkedMapValue() {
        this(0);
    }

    public LinkedMapValue(int variableId) {
        super(variableId);
    }

    private LinkedMapValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new LinkedMapValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Collections.LinkedMap.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Collections.LinkedMap.createBeanFromSpecialTypeId(_t_);
    }
}
