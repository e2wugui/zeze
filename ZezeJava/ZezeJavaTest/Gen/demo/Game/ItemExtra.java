// auto-generated @formatter:off
package demo.Game;

import org.jspecify.annotations.Nullable;

public final class ItemExtra extends Zeze.Transaction.DynamicBean.Typed<ItemExtra> {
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
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        var _t_ = _b_.typeId();
        if (_t_ == 8689734535489661637L)
            return 1L; // demo.Game.BItemExtraEquip
        if (_t_ == 2950450135948092824L)
            return 2L; // demo.Game.BItemExtraConsumable
        throw new UnsupportedOperationException("Unknown Bean! dynamic@demo.Game.ItemExtra:" + _t_);
    }

    @Override
    protected Zeze.Transaction.@Nullable Bean toBean(long _t_) {
        if (_t_ == 1L)
            return new demo.Game.BItemExtraEquip();
        if (_t_ == 2L)
            return new demo.Game.BItemExtraConsumable();
        return null;
    }
}
