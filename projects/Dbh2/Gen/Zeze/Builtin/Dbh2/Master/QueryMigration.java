// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class QueryMigration extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BMigrationRef.Data, Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = 958315225;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47361562688217
    static { register(TypeId_, QueryMigration.class); }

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

    public QueryMigration() {
        Argument = new Zeze.Builtin.Dbh2.Master.BMigrationRef.Data();
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
    }

    public QueryMigration(Zeze.Builtin.Dbh2.Master.BMigrationRef.Data arg) {
        Argument = arg;
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationStatus.Data();
    }
}
