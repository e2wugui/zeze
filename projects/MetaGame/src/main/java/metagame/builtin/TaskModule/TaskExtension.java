// auto-generated @formatter:off
package metagame.builtin.TaskModule;

public final class TaskExtension extends Zeze.Transaction.DynamicBean.Typed<TaskExtension> {
    public TaskExtension() {
        this(0);
    }

    public TaskExtension(int variableId) {
        super(variableId);
    }

    private TaskExtension(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new TaskExtension(variableId(), value);
    }

    @Override
    protected Zeze.Schema.DynamicDef definition() {
        return metagame.builtin.TaskModule.TaskModuleSchema.$TaskExtension;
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
            return metagame.builtin.TaskModule.TaskModuleSchema.$TaskExtension;
        }

        @Override
        public TaskExtension toBean() {
            var bean = new TaskExtension();
            bean.assign(this);
            return bean;
        }
    }
}
