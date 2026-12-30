// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class TimerObj extends Zeze.Transaction.DynamicBean.Typed<TimerObj> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Timer.TimerObj")
            .candidate(-6995089347718168392L, BCronTimer.class)
            .candidate(1832177636612857692L, BSimpleTimer.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_Zeze_Builtin_Timer_BCronTimer = -6995089347718168392L;
    public static final long TYPEID_Zeze_Builtin_Timer_BSimpleTimer = 1832177636612857692L;

    public TimerObj() {
        this(0);
    }

    public TimerObj(int variableId) {
        super(variableId);
    }

    private TimerObj(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new TimerObj(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
