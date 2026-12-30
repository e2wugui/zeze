// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

public final class OnlineUserData extends Zeze.Transaction.DynamicBean.Typed<OnlineUserData> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Game.Online.OnlineUserData").extensible()
            .candidate(5020093653412966560L, Zeze.Builtin.Timer.BOnlineTimers.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
