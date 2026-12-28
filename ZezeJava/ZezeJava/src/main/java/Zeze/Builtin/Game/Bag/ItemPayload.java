// auto-generated @formatter:off
package Zeze.Builtin.Game.Bag;

public final class ItemPayload extends Zeze.Transaction.DynamicBean.Typed<ItemPayload> {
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
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Game.Bag.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Game.Bag.createBeanFromSpecialTypeId(_t_);
    }
}
