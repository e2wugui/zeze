// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

public class Acquire extends Zeze.Raft.RaftRpc<Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquireParam, Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam> {
    public static final int ModuleId_ = 11001;
    public static final int ProtocolId_ = 1464382584;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47250399605880
    static { register(TypeId_, Acquire.class); }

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

    public Acquire() {
        Argument = new Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquireParam();
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam();
    }

    public Acquire(Zeze.Builtin.GlobalCoordinatorWithRaft.BAcquireParam arg) {
        Argument = arg;
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam();
    }
}
