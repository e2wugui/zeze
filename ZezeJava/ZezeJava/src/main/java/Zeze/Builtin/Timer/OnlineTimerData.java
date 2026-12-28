// auto-generated @formatter:off
package Zeze.Builtin.Timer;

public final class OnlineTimerData extends Zeze.Transaction.DynamicBean.Typed<OnlineTimerData> {
    public OnlineTimerData() {
        this(0);
    }

    public OnlineTimerData(int variableId) {
        super(variableId);
    }

    private OnlineTimerData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new OnlineTimerData(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Component.Timer.getOnlineSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Component.Timer.createOnlineBeanFromSpecialTypeId(_t_);
    }
}
