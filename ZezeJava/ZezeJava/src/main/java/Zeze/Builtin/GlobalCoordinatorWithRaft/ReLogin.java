// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

public class ReLogin extends Zeze.Raft.RaftRpc<Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam, Zeze.Transaction.EmptyBean> {
    public static final int ModuleId_ = 11001;
    public static final int ProtocolId_ = 1597555632;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47250532778928
    static { register(TypeId_, ReLogin.class); }

    @Override
    public int getModuleId() {
        return ModuleId_;
    }

    @Override
    public int getProtocolId() {
        return ProtocolId_;
    }

    @Override
    public long getTypeId() {
        return TypeId_;
    }

    public ReLogin() {
        Argument = new Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam();
        Result = Zeze.Transaction.EmptyBean.instance;
    }

    public ReLogin(Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.instance;
    }
}
