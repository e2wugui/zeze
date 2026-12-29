// auto-generated @formatter:off
package demo.Game;

public final class ItemExtra extends Zeze.Transaction.DynamicBean.Typed<ItemExtra> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("demo.Game.ItemExtra").bean()
            .candidate(1L, BItemExtraEquip.class)
            .candidate(2L, BItemExtraConsumable.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
