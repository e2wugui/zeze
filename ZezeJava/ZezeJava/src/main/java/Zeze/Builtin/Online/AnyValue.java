// auto-generated @formatter:off
package Zeze.Builtin.Online;

public final class AnyValue extends Zeze.Transaction.DynamicBean.Typed<AnyValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Online.AnyValue").extensible()
            .candidate(5020093653412966560L, Zeze.Builtin.Timer.BOnlineTimers.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
