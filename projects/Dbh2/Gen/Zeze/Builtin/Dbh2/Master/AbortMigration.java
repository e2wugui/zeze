// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class AbortMigration extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BMigrationRef.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = 915802795;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47361520175787
    static { register(TypeId_, AbortMigration.class); }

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

    public AbortMigration() {
        Argument = new Zeze.Builtin.Dbh2.Master.BMigrationRef.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public AbortMigration(Zeze.Builtin.Dbh2.Master.BMigrationRef.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
