// auto-generated @formatter:off
package Zeze.Builtin.Online;

public final class AnyValue extends Zeze.Transaction.DynamicBean.Typed<AnyValue> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Online.AnyValue").extensible().bean()
            .candidate(5020093653412966560L, Zeze.Builtin.Timer.BOnlineTimers.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
