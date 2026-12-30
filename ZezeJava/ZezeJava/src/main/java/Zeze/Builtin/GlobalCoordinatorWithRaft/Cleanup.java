// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

public class Cleanup extends Zeze.Raft.RaftRpc<Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeel, Zeze.Transaction.EmptyBean> {
    public static final int ModuleId_ = 11001;
    public static final int ProtocolId_ = -2016071879; // 2278895417
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47251214118713
    static { register(TypeId_, Cleanup.class); }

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

    public Cleanup() {
        Argument = new Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeel();
        Result = Zeze.Transaction.EmptyBean.instance;
    }

    public Cleanup(Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeel arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.instance;
    }
}
