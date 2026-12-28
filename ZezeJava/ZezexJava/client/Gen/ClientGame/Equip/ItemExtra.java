// auto-generated @formatter:off
package ClientGame.Equip;

import org.jspecify.annotations.Nullable;

public final class ItemExtra extends Zeze.Transaction.DynamicBean.Typed<ItemExtra> {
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
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == -6414823809446200925L)
            return -6414823809446200925L; // ClientGame.Item.BHorseExtra
        if (_t_ == -5635260117858385112L)
            return -5635260117858385112L; // ClientGame.Item.BFoodExtra
        if (_t_ == 1076067654005167423L)
            return 1076067654005167423L; // ClientGame.Equip.BEquipExtra
        throw new UnsupportedOperationException("Unknown Bean! dynamic@ClientGame.Equip.ItemExtra:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == -6414823809446200925L)
            return new ClientGame.Item.BHorseExtra();
        if (_t_ == -5635260117858385112L)
            return new ClientGame.Item.BFoodExtra();
        if (_t_ == 1076067654005167423L)
            return new ClientGame.Equip.BEquipExtra();
        return null;
    }
}
