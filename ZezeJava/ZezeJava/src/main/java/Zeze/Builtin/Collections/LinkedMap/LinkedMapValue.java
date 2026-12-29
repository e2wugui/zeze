// auto-generated @formatter:off
package Zeze.Builtin.Collections.LinkedMap;

public final class LinkedMapValue extends Zeze.Transaction.DynamicBean.Typed<LinkedMapValue> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Collections.LinkedMap.LinkedMapValue").extensible().bean().build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
