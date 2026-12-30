// auto-generated @formatter:off
package ClientGame.Equip;

public final class ItemExtra extends Zeze.Transaction.DynamicBean.Typed<ItemExtra> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("ClientGame.Equip.ItemExtra")
            .candidate(-6414823809446200925L, ClientGame.Item.BHorseExtra.class)
            .candidate(-5635260117858385112L, ClientGame.Item.BFoodExtra.class)
            .candidate(1076067654005167423L, BEquipExtra.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_ClientGame_Item_BHorseExtra = -6414823809446200925L;
    public static final long TYPEID_ClientGame_Item_BFoodExtra = -5635260117858385112L;
    public static final long TYPEID_ClientGame_Equip_BEquipExtra = 1076067654005167423L;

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
