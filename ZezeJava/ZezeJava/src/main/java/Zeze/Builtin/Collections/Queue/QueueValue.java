// auto-generated @formatter:off
package Zeze.Builtin.Collections.Queue;

public final class QueueValue extends Zeze.Transaction.DynamicBean.Typed<QueueValue> {
    public QueueValue() {
        this(0);
    }

    public QueueValue(int variableId) {
        super(variableId);
    }

    private QueueValue(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new QueueValue(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Collections.Queue.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Collections.Queue.createBeanFromSpecialTypeId(_t_);
    }
}
