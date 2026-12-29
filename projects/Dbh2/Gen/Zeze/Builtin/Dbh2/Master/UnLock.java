// auto-generated @formatter:off
package Zeze.Builtin.Dbh2.Master;

public class UnLock extends Zeze.Net.Rpc<Zeze.Builtin.Dbh2.Master.BLockId.Data, Zeze.Transaction.EmptyBean.Data> {
    public static final int ModuleId_ = 11027;
    public static final int ProtocolId_ = -2083551535; // 2211415761
    public static final long TypeId_ = Zeze.Net.Protocol.makeTypeId(ModuleId_, ProtocolId_); // 47362815788753
    static { register(TypeId_, UnLock.class); }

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

    public static final int eLockIdMismatch = 2;

    public UnLock() {
        Argument = new Zeze.Builtin.Dbh2.Master.BLockId.Data();
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }

    public UnLock(Zeze.Builtin.Dbh2.Master.BLockId.Data arg) {
        Argument = arg;
        Result = Zeze.Transaction.EmptyBean.Data.instance;
    }
}
