// auto-generated @formatter:off
package Zeze.Builtin.Game.Online;

public final class OnlineUserData extends Zeze.Transaction.DynamicBean.Typed<OnlineUserData> {
    public OnlineUserData() {
        this(0);
    }

    public OnlineUserData(int variableId) {
        super(variableId);
    }

    private OnlineUserData(int variableId, Zeze.Transaction.Bean value) {
        super(variableId, value);
    }

    @Override
    protected Zeze.Transaction.DynamicBean createCopy(Zeze.Transaction.Bean value) {
        return new OnlineUserData(variableId(), value);
    }

    @Override
    protected long toTypeId(Zeze.Transaction.Bean _b_) {
        return Zeze.Game.Online.getSpecialTypeIdFromBean(_b_);
    }

    @Override
    protected Zeze.Transaction.Bean toBean(long _t_) {
        return Zeze.Game.Online.createBeanFromSpecialTypeId(_t_);
    }
}
