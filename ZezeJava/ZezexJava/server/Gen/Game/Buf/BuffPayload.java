// auto-generated @formatter:off
package Game.Buf;

public final class BuffPayload extends Zeze.Transaction.DynamicBean.Typed<BuffPayload> {
    public static final Zeze.Schema.DynamicDef SCHEMA = Zeze.Schema.dynamic("Game.Buf.BuffPayload").bean()
            .candidate(7506982410669108623L, BBufExtra.class)
            .build();

    public static final Zeze.DynamicRegistry REGISTRY = new Zeze.DynamicRegistry(SCHEMA);

    public static final long TYPEID_Game_Buf_BBufExtra = 7506982410669108623L;

    public BuffPayload() {
        this(0);
    }

    public BuffPayload(int variableId) {
        super(variableId);
    }

    private BuffPayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new BuffPayload(variableId(), value);
    }

    @Override
    protected Zeze.DynamicRegistry registry() {
        return REGISTRY;
    }
}
