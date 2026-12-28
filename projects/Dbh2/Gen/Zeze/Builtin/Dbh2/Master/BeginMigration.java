// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class BeginMigration extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BBeginMigration.Data, Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = 1189926562;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47361794299554
    static { register(TypeId_, BeginMigration.class); }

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

    public BeginMigration() {
        Argument = new Zeze.Builtin.Dbh2.Master.BBeginMigration.Data();
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data();
    }

    public BeginMigration(Zeze.Builtin.Dbh2.Master.BBeginMigration.Data arg) {
        Argument = arg;
        Result = new Zeze.Builtin.Dbh2.Master.BMigrationPlan.Data();
    }
}
