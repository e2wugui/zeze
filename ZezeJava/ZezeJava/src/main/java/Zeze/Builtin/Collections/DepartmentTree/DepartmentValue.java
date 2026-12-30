// auto-generated @formatter:off
package Zeze.Builtin.Collections.DepartmentTree;

public final class DepartmentValue extends Zeze.Transaction.DynamicBean.Typed<DepartmentValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Collections.DepartmentTree.DepartmentValue").extensible().build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
