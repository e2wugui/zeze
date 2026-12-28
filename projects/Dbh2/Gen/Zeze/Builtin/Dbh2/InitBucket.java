// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

public class InitBucket extends Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BInitBucket.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11026;
    public static final int ProtocolId_ = -2106187323; // 2188779973
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47358498185669
    static { register(TypeId_, InitBucket.class); }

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

    public InitBucket() {
        Argument = new Zeze.Builtin.Dbh2.BInitBucket.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public InitBucket(Zeze.Builtin.Dbh2.BInitBucket.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
