// auto-generated @formatter:off
package demo.Module1;

public final class ValuePayload extends Zeze.Transaction.DynamicBean.Typed<ValuePayload> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamic("demo.Module1.ValuePayload").bean().data()
            .candidate(1L, demo.Bean1.class)
            .candidate(2L, BSimple.class)
            .candidate(3L, BItem.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_demo_Bean1 = 1L;
    public static final long TYPEID_demo_Module1_BSimple = 2L;
    public static final long TYPEID_demo_Module1_BItem = 3L;

    public ValuePayload() {
        this(0);
    }

    public ValuePayload(int variableId) {
        super(variableId);
    }

    private ValuePayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new ValuePayload(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }

    @Override
    public Data toData() {
        var data = new Data();
        data.assign(this);
        return data;
    }

    public static final class Data extends Zeze.Transaction.DynamicData.Typed<Data> {
        @Override
        protected Zeze.Metadata.DynamicRegistry registry() {
            return REGISTRY;
        }

        @Override
        public ValuePayload toBean() {
            var bean = new ValuePayload();
            bean.assign(this);
            return bean;
        }
    }
}
