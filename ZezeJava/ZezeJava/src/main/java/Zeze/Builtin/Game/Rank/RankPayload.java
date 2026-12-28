// auto-generated @formatter:off
package Zeze.Builtin.Game.Rank;

public final class RankPayload extends Zeze.Transaction.DynamicBean.Typed<RankPayload> {
    public RankPayload() {
        this(0);
    }

    public RankPayload(int variableId) {
        super(variableId);
    }

    private RankPayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new RankPayload(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Game.Rank.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Game.Rank.createBeanFromSpecialTypeId(_t_);
    }
}
