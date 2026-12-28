// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class RegisterCommitServer extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = -507066678; // 3787900618
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47364392273610
    static { register(TypeId_, RegisterCommitServer.class); }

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

    public RegisterCommitServer() {
        Argument = new Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public RegisterCommitServer(Zeze.Builtin.Dbh2.Master.BCommitServerInfo.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
