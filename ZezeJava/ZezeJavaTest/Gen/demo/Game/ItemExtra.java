// auto-generated @formatter:off
package demo.Game;

public final class ItemExtra extends Zeze.Transaction.DynamicBean.Typed<ItemExtra> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("demo.Game.ItemExtra")
            .candidate(1L, BItemExtraEquip.class)
            .candidate(2L, BItemExtraConsumable.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_demo_Game_BItemExtraEquip = 1L;
    public static final long TYPEID_demo_Game_BItemExtraConsumable = 2L;

    public ItemExtra() {
        this(0);
    }

    public ItemExtra(int variableId) {
        super(variableId);
    }

    private ItemExtra(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new ItemExtra(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
