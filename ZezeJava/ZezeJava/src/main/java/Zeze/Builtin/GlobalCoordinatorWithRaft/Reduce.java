// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

public class Reduce extends Zeze.Raft.RaftRpc<Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam, Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam> {
    public static final int ModuleId_ = 11001;
    public static final int ProtocolId_ = -2031171470; // 2263795826
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47251199019122
    static { register(TypeId_, Reduce.class); }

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

    public Reduce() {
        Argument = new Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam();
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam();
    }

    public Reduce(Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam arg) {
        Argument = arg;
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BReduceParam();
    }
}
