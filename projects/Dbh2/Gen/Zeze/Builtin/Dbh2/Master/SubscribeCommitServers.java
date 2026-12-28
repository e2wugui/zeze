// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class SubscribeCommitServers extends Zeze.Net.Rpc<Zeze.Transaction.EmptyBean.Data, Zeze.Builtin.Dbh2.Master.BCommitServerList.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = -436336922; // 3858630374
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47364463003366
    static { register(TypeId_, SubscribeCommitServers.class); }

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

    public SubscribeCommitServers() {
        Argument = Zeze.Transaction.EmptyBean.Data.instance;
        Result = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
    }
}
