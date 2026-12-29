// auto-generated @formatter:off
package Zeze.Builtin.Game.Rank;

public final class RankPayload extends Zeze.Transaction.DynamicBean.Typed<RankPayload> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Zeze.Builtin.Game.Rank.RankPayload").extensible().bean()
            .candidate(4031590576404079301L, BValueLong.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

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
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
