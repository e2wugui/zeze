// auto-generated @formatter:off
package dynamicred.Demo;

public final class QuantityValue extends Zeze.Transaction.DynamicBean.Typed<QuantityValue> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("dynamicred.Demo.QuantityValue").bean()
            .candidate(7L, Quantity.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
