// auto-generated @formatter:off
package Zeze.Builtin.Dbh2;

public class ActivateBucket extends Zeze.Raft.RaftRpc<Zeze.Builtin.Dbh2.BActivateBucket.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11026;
    public static final int ProtocolId_ = 923730913;
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47357233136609
    static { register(TypeId_, ActivateBucket.class); }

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

    public ActivateBucket() {
        Argument = new Zeze.Builtin.Dbh2.BActivateBucket.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public ActivateBucket(Zeze.Builtin.Dbh2.BActivateBucket.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
