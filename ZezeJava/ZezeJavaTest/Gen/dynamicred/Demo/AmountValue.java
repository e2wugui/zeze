// auto-generated @formatter:off
package dynamicred.Demo;

public final class AmountValue extends Zeze.Transaction.DynamicBean.Typed<AmountValue> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("dynamicred.Demo.AmountValue").bean()
            .candidate(7L, Amount.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
