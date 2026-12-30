// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class TimerCustomData extends Zeze.Transaction.DynamicBean.Typed<TimerCustomData> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Timer.TimerCustomData").extensible()
            .candidate(-8019295337231502138L, BOfflineAccountCustom.class)
            .candidate(-2195913431542088885L, Zeze.Builtin.Game.Online.BDelayLogoutCustom.class)
            .candidate(-124522910617189691L, BOfflineRoleCustom.class)
            .candidate(8209690781023670883L, Zeze.Builtin.Online.BDelayLogoutCustom.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public TimerCustomData() {
        this(0);
    }

    public TimerCustomData(int variableId) {
        super(variableId);
    }

    private TimerCustomData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new TimerCustomData(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
