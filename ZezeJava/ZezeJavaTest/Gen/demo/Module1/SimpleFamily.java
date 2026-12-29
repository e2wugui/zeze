// auto-generated @formatter:off
package demo.Module1;

public final class SimpleFamily extends Zeze.Transaction.DynamicBean.Typed<SimpleFamily> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamic("demo.Module1.SimpleFamily").bean().data()
            .candidate(4513771153805810055L, BSimple.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_demo_Module1_BSimple = 4513771153805810055L;

    public SimpleFamily() {
        this(0);
    }

    public SimpleFamily(int variableId) {
        super(variableId);
    }

    private SimpleFamily(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new SimpleFamily(variableId(), value);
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
        public SimpleFamily toBean() {
            var bean = new SimpleFamily();
            bean.assign(this);
            return bean;
        }
    }
}
