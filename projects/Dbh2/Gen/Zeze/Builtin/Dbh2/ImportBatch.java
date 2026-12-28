// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

public class ImportBatch extends Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BImportBatch.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11026;
    public static final int ProtocolId_ = -1016613634; // 3278353662
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47359587759358
    static { register(TypeId_, ImportBatch.class); }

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

    public ImportBatch() {
        Argument = new Zeze.Builtin.Dbh2.BImportBatch.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public ImportBatch(Zeze.Builtin.Dbh2.BImportBatch.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
