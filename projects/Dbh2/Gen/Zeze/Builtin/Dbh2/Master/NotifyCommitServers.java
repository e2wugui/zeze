// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class NotifyCommitServers extends Zeze.Net.Protocol<Zeze.Builtin.Dbh2.Master.BCommitServerList.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = 599546100;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47361203919092
    static { register(TypeId_, NotifyCommitServers.class); }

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

    public NotifyCommitServers() {
        Argument = new Zeze.Builtin.Dbh2.Master.BCommitServerList.Data();
    }

    public NotifyCommitServers(Zeze.Builtin.Dbh2.Master.BCommitServerList.Data arg) {
        Argument = arg;
    }
}
