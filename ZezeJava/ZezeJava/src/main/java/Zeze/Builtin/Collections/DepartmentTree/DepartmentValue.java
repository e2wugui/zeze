// auto-generated @formatter:off
package Zeze.Builtin.Collections.DepartmentTree;

public final class DepartmentValue extends Zeze.Transaction.DynamicBean.Typed<DepartmentValue> {
    public DepartmentValue() {
        this(0);
    }

    public DepartmentValue(int variableId) {
        super(variableId);
    }

    private DepartmentValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new DepartmentValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Collections.DepartmentTree.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Collections.DepartmentTree.createBeanFromSpecialTypeId(_t_);
    }
}
