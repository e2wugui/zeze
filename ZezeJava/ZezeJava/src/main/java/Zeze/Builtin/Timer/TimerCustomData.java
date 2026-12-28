// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class TimerCustomData extends Zeze.Transaction.DynamicBean.Typed<TimerCustomData> {
    public TimerCustomData() {
        this(0);
    }

    public TimerCustomData(int variableId) {
        super(variableId);
    }

    private TimerCustomData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new TimerCustomData(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Component.Timer.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Component.Timer.createBeanFromSpecialTypeId(_t_);
    }
}
