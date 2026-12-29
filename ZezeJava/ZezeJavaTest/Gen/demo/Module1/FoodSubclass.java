// auto-generated @formatter:off
package demo.Module1;

public final class FoodSubclass extends Zeze.Transaction.DynamicBean.Typed<FoodSubclass> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamic("demo.Module1.FoodSubclass").bean().data()
            .candidate(1L, demo.Bean1.class)
            .candidate(2L, BSimple.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_demo_Bean1 = 1L;
    public static final long TYPEID_demo_Module1_BSimple = 2L;

    public FoodSubclass() {
        this(0);
    }

    public FoodSubclass(int variableId) {
        super(variableId);
    }

    private FoodSubclass(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new FoodSubclass(variableId(), value);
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
        public FoodSubclass toBean() {
            var bean = new FoodSubclass();
            bean.assign(this);
            return bean;
        }
    }
}
