// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class OnlineTimerData extends Zeze.Transaction.DynamicBean.Typed<OnlineTimerData> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Timer.OnlineTimerData").extensible().build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public OnlineTimerData() {
        this(0);
    }

    public OnlineTimerData(int variableId) {
        super(variableId);
    }

    private OnlineTimerData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new OnlineTimerData(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
