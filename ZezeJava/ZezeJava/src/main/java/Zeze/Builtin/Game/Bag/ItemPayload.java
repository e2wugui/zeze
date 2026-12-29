// auto-generated @formatter:off
package Zeze.Builtin.Game.Bag;

public final class ItemPayload extends Zeze.Transaction.DynamicBean.Typed<ItemPayload> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Game.Bag.ItemPayload").extensible().bean().build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

    public ItemPayload() {
        this(0);
    }

    public ItemPayload(int variableId) {
        super(variableId);
    }

    private ItemPayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new ItemPayload(variableId(), value);
    }

    @Override
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
