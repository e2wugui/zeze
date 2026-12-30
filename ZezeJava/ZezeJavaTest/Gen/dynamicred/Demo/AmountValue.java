// auto-generated @formatter:off
package dynamicred.Demo;

public final class AmountValue extends Zeze.Transaction.DynamicBean.Typed<AmountValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("dynamicred.Demo.AmountValue")
            .candidate(7L, Amount.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
