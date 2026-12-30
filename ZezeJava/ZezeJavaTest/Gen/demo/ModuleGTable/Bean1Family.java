// auto-generated @formatter:off
package demo.ModuleGTable;

public final class Bean1Family extends Zeze.Transaction.DynamicBean.Typed<Bean1Family> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("demo.ModuleGTable.Bean1Family")
            .candidate(-7194090735740848088L, Bean1.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_demo_ModuleGTable_Bean1 = -7194090735740848088L;

    public Bean1Family() {
        this(0);
    }

    public Bean1Family(int variableId) {
        super(variableId);
    }

    private Bean1Family(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new Bean1Family(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
