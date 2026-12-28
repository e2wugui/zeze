// auto-generated @formatter:off
package demo.Module1;

public final class CustomPayload extends Zeze.Transaction.DynamicBean.Typed<CustomPayload> {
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
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return demo.Module1.ModuleModule1.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return demo.Module1.ModuleModule1.createBeanFromSpecialTypeId(_t_);
    }

    @Override
    public Data toData() {
        var data = new Data();
        data.assign(this);
        return data;
    }

    public static final class Data extends Zeze.Transaction.DynamicData.Typed<Data> {
        @Override
        protected long toTypeId(Zeze.Transaction.Data _d_) {
            return demo.Module1.ModuleModule1.getSpecialTypeIdFromBean(_d_);
        }

        @Override
        protected Zeze.Transaction.Data toData(long _t_) {
            return demo.Module1.ModuleModule1.createDataFromSpecialTypeId(_t_);
        }

        @Override
        public CustomPayload toBean() {
            var bean = new CustomPayload();
            bean.assign(this);
            return bean;
        }
    }
}
