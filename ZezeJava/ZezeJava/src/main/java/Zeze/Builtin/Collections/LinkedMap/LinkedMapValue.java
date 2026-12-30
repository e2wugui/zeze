// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

public final class LinkedMapValue extends Zeze.Transaction.DynamicBean.Typed<LinkedMapValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Collections.LinkedMap.LinkedMapValue").extensible().build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
