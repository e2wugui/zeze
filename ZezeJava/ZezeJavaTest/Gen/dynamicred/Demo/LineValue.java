// auto-generated @formatter:off
package dynamicred.Demo;

public final class LineValue extends Zeze.Transaction.DynamicBean.Typed<LineValue> {
    public static final Zeze.Metadata.Schema.DynamicDef SCHEMA = Zeze.Metadata.Schema.dynamicBeanOnly("dynamicred.Demo.LineValue")
            .candidate(11L, Line.class)
            .build();

    public static final Zeze.Metadata.DynamicRegistry REGISTRY = new Zeze.Metadata.DynamicRegistry(SCHEMA);

    public static final long TYPEID_dynamicred_Demo_Line = 11L;

    public LineValue() {
        this(0);
    }

    public LineValue(int variableId) {
        super(variableId);
    }

    private LineValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new LineValue(variableId(), value);
    }

    @Override
    protected Zeze.Metadata.DynamicRegistry registry() {
        return REGISTRY;
    }
}
