// auto-generated @formatter:off
package Zeze.Builtin.Game.Rank;

public final class RankPayload extends Zeze.Transaction.DynamicBean.Typed<RankPayload> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("Zeze.Builtin.Game.Rank.RankPayload").extensible()
            .candidate(4031590576404079301L, BValueLong.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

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
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
