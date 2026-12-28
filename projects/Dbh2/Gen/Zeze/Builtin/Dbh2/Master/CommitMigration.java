// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class CommitMigration extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BMigrationRef.Data, Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = 613732855;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47361218105847
    static { register(TypeId_, CommitMigration.class); }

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

    public CommitMigration() {
        Argument = new Zeze.Builtin.Dbh2.Master.BMigrationRef.Data();
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
    }

    public CommitMigration(Zeze.Builtin.Dbh2.Master.BMigrationRef.Data arg) {
        Argument = arg;
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
    }
}
