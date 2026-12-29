// auto-generated @formatter:off
package metagame.builtin.World;

public final class ObjectData extends Zeze.Transaction.DynamicBean.Typed<ObjectData> {
    public ObjectData() {
        this(0);
    }

    public ObjectData(int variableId) {
        super(variableId);
    }

    private ObjectData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new ObjectData(variableId(), value);
    }

    @Override
    protected Zeze.Schema.DynamicDef definition() {
        return metagame.builtin.World.WorldSchema.$ObjectData;
    }

    @Override
    public Data toData() {
        var data = new Data();
        data.assign(this);
        return data;
    }

    public static final class Data extends Zeze.Transaction.DynamicData.Typed<Data> {
        @Override
        protected Zeze.Schema.DynamicDef definition() {
            return metagame.builtin.World.WorldSchema.$ObjectData;
        }

        @Override
        public ObjectData toBean() {
            var bean = new ObjectData();
            bean.assign(this);
            return bean;
        }
    }
}
