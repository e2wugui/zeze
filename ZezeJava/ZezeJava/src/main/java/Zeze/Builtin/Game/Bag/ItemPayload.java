// auto-generated @formatter:off
package Zeze.Builtin.Game.Bag;

public final class ItemPayload extends Zeze.Transaction.DynamicBean.Typed<ItemPayload> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Game.Bag.ItemPayload").extensible().build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
