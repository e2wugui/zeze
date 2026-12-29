// auto-generated @formatter:off
package demo.Module1;

public final class CustomPayload extends Zeze.Transaction.DynamicBean.Typed<CustomPayload> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamic("demo.Module1.CustomPayload").extensible().bean().data()
            .candidate(-1770669781233931946L, BItem.class)
            .candidate(-410057899348847631L, demo.Bean1.class)
            .candidate(4513771153805810055L, BSimple.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public CustomPayload() {
        this(0);
    }

    public CustomPayload(int variableId) {
        super(variableId);
    }

    private CustomPayload(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new CustomPayload(variableId(), value);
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
        public CustomPayload toBean() {
            var bean = new CustomPayload();
            bean.assign(this);
            return bean;
        }
    }
}
