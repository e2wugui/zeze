// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

public final class OnlineUserData extends Zeze.Transaction.DynamicBean.Typed<OnlineUserData> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Game.Online.OnlineUserData").extensible().bean()
            .candidate(5020093653412966560L, Zeze.Builtin.Timer.BOnlineTimers.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

    public OnlineUserData() {
        this(0);
    }

    public OnlineUserData(int variableId) {
        super(variableId);
    }

    private OnlineUserData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new OnlineUserData(variableId(), value);
    }

    @Override
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
