// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class OnlineTimerData extends Zeze.Transaction.DynamicBean.Typed<OnlineTimerData> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Timer.OnlineTimerData").extensible().bean().build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
