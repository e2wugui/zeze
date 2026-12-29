// auto-generated @formatter:off
package Zeze.Builtin.Collections.DepartmentTree;

public final class DepartmentValue extends Zeze.Transaction.DynamicBean.Typed<DepartmentValue> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Collections.DepartmentTree.DepartmentValue").extensible().bean().build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
