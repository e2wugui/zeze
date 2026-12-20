// auto-generated @formatter:off
package Zeze.Builtin.ServiceManagerWithRaft;

public class AllocateId extends Zeze.Raft.RaftRpc<Zeze.Util.BAllocateIdArgument, Zeze.Util.BAllocateIdResult> {
    public static final int ModuleId_ = 11022;
    public static final int ProtocolId_ = -776297405; // 3518669891
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47342648206403
    static { register(TypeId_, AllocateId.class); }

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

    public AllocateId() {
        Argument = new Zeze.Util.BAllocateIdArgument();
        Result = new Zeze.Util.BAllocateIdResult();
    }

    public AllocateId(Zeze.Util.BAllocateIdArgument arg) {
        Argument = arg;
        Result = new Zeze.Util.BAllocateIdResult();
    }
}
