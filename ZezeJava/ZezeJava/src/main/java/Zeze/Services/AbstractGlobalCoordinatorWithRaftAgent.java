// auto-generated @formatter:off
package Zeze.Services;

public abstract class AbstractGlobalCoordinatorWithRaftAgent implements Zeze.IModule {
    public static final int ModuleId = 11001;
    public static final String ModuleName = "GlobalCoordinatorWithRaftAgent";
    public static final String ModuleFullName = "Zeze.Services.GlobalCoordinatorWithRaftAgent";
    public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module().build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }
    @Override public boolean isBuiltin() { return true; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    public void RegisterProtocols(Zeze.Net.Service service) {
        var _reflect = new Zeze.Util.Reflect(getClass());
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire.class, Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.Acquire::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessAcquireResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessAcquireResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47250399605880L, factoryHandle); // 11001, 1464382584
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce.class, Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce::new;
            factoryHandle.Handle = this::ProcessReduceRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessReduceRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessReduceRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47251199019122L, factoryHandle); // 11001, -2031171470
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.Login.class, Zeze.Builtin.GlobalCoordinatorWithRaft.Login.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.Login::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessLoginResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessLoginResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47249741456928L, factoryHandle); // 11001, 806233632
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin.class, Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.ReLogin::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessReLoginResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessReLoginResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47250532778928L, factoryHandle); // 11001, 1597555632
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose.class, Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.NormalClose::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessNormalCloseResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessNormalCloseResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47252586613414L, factoryHandle); // 11001, -643577178
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.Cleanup.class, Zeze.Builtin.GlobalCoordinatorWithRaft.Cleanup.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.Cleanup::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCleanupResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCleanupResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47251214118713L, factoryHandle); // 11001, -2016071879
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive.class, Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.GlobalCoordinatorWithRaft.KeepAlive::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessKeepAliveResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessKeepAliveResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47251213940002L, factoryHandle); // 11001, -2016250590
        }
    }

    public static void UnRegisterProtocols(Zeze.Net.Service service) {
        service.getFactorys().remove(47250399605880L);
        service.getFactorys().remove(47251199019122L);
        service.getFactorys().remove(47249741456928L);
        service.getFactorys().remove(47250532778928L);
        service.getFactorys().remove(47252586613414L);
        service.getFactorys().remove(47251214118713L);
        service.getFactorys().remove(47251213940002L);
    }

    public void RegisterZezeTables(Zeze.Application zeze) {
    }

    public void UnRegisterZezeTables(Zeze.Application zeze) {
    }

    public static void RegisterRocksTables(Zeze.Raft.RocksRaft.Rocks rocks) {
    }

    protected abstract long ProcessReduceRequest(Zeze.Builtin.GlobalCoordinatorWithRaft.Reduce r) throws Exception;
}
