// auto-generated @formatter:off
package Zeze.Builtin.GlobalCoordinatorWithRaft;

public class Login extends Zeze.Raft.RaftRpc<Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam, Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeelConfig> {
    public static final int ModuleId_ = 11001;
    public static final int ProtocolId_ = 806233632;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47249741456928
    static { register(TypeId_, Login.class); }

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

    public Login() {
        Argument = new Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam();
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeelConfig();
    }

    public Login(Zeze.Builtin.GlobalCoordinatorWithRaft.BLoginParam arg) {
        Argument = arg;
        Result = new Zeze.Builtin.GlobalCoordinatorWithRaft.BAchillesHeelConfig();
    }
}
