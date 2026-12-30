// auto-generated @formatter:off
package Zeze.Builtin.Collections.Queue;

public final class QueueValue extends Zeze.Transaction.DynamicBean.Typed<QueueValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Collections.Queue.QueueValue").extensible()
            .candidate(-1042898139461326074L, Zeze.Builtin.Online.BNotify.class)
            .candidate(663625160021568926L, Zeze.Builtin.Game.Online.BNotify.class)
            .candidate(6060766480176216446L, Zeze.Builtin.DelayRemove.BTableKey.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public QueueValue() {
        this(0);
    }

    public QueueValue(int variableId) {
        super(variableId);
    }

    private QueueValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new QueueValue(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
