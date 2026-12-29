// auto-generated @formatter:off
package Zeze.Dbh2;

public abstract class AbstractDbh2 implements Zeze.IModule {
    public static final int ModuleId = 11026;
    public static final String ModuleName = "Dbh2";
    public static final String ModuleFullName = "Zeze.Dbh2.Dbh2";
    public static final Zeze.Schema.ModuleDef SCHEMA = Zeze.Schema.module(ModuleFullName)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }
    @Override public boolean isBuiltin() { return true; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    public static final int eBucketNotReady = 1;
    public static final int eEpochMismatch = 2;
    public static final int eBucketMigrating = 3;
    public static final int eDuplicateTid = 4;
    public static final int eFenceRejected = 5;
    public static final int eImportFenced = 6;
    public static final int eKeyOutOfRange = 7;
    public static final int eFenceActivateIfAbsent = 1;
    public static final int eFenceAdvanceActive = 2;
    public static final int eFenceCheckFloor = 3;
    public static final int eFenceAdvanceFloor = 4;

    public void RegisterProtocols(Zeze.Net.Service service) {
        var _reflect = new Zeze.Util.Reflect(getClass());
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.InitBucket.class, Zeze.Builtin.Dbh2.InitBucket.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.InitBucket::new;
            factoryHandle.Handle = this::ProcessInitBucketRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessInitBucketRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessInitBucketRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47358498185669L, factoryHandle); // 11026, -2106187323
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.ImportBatch.class, Zeze.Builtin.Dbh2.ImportBatch.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.ImportBatch::new;
            factoryHandle.Handle = this::ProcessImportBatchRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessImportBatchRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessImportBatchRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47359587759358L, factoryHandle); // 11026, -1016613634
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.ActivateBucket.class, Zeze.Builtin.Dbh2.ActivateBucket.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.ActivateBucket::new;
            factoryHandle.Handle = this::ProcessActivateBucketRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessActivateBucketRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessActivateBucketRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47357233136609L, factoryHandle); // 11026, 923730913
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Get.class, Zeze.Builtin.Dbh2.Get.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Get::new;
            factoryHandle.Handle = this::ProcessGetRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessGetRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessGetRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47356839198180L, factoryHandle); // 11026, 529792484
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.PrepareBatch.class, Zeze.Builtin.Dbh2.PrepareBatch.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.PrepareBatch::new;
            factoryHandle.Handle = this::ProcessPrepareBatchRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessPrepareBatchRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessPrepareBatchRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47360344602230L, factoryHandle); // 11026, -259770762
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.CommitBatch.class, Zeze.Builtin.Dbh2.CommitBatch.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.CommitBatch::new;
            factoryHandle.Handle = this::ProcessCommitBatchRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCommitBatchRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCommitBatchRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47357049712520L, factoryHandle); // 11026, 740306824
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.UndoBatch.class, Zeze.Builtin.Dbh2.UndoBatch.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.UndoBatch::new;
            factoryHandle.Handle = this::ProcessUndoBatchRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessUndoBatchRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessUndoBatchRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47357555155327L, factoryHandle); // 11026, 1245749631
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Walk.class, Zeze.Builtin.Dbh2.Walk.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Walk::new;
            factoryHandle.Handle = this::ProcessWalkRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessWalkRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessWalkRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47356866459183L, factoryHandle); // 11026, 557053487
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.WalkKey.class, Zeze.Builtin.Dbh2.WalkKey.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.WalkKey::new;
            factoryHandle.Handle = this::ProcessWalkKeyRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessWalkKeyRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessWalkKeyRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47357793622820L, factoryHandle); // 11026, 1484217124
        }
    }

    public static void UnRegisterProtocols(Zeze.Net.Service service) {
        service.getFactorys().remove(47358498185669L);
        service.getFactorys().remove(47359587759358L);
        service.getFactorys().remove(47357233136609L);
        service.getFactorys().remove(47356839198180L);
        service.getFactorys().remove(47360344602230L);
        service.getFactorys().remove(47357049712520L);
        service.getFactorys().remove(47357555155327L);
        service.getFactorys().remove(47356866459183L);
        service.getFactorys().remove(47357793622820L);
    }

    public void RegisterZezeTables(Zeze.Application zeze) {
    }

    public void UnRegisterZezeTables(Zeze.Application zeze) {
    }

    public static void RegisterRocksTables(Zeze.Raft.RocksRaft.Rocks rocks) {
    }

    protected abstract long ProcessInitBucketRequest(Zeze.Builtin.Dbh2.InitBucket r) throws Exception;
    protected abstract long ProcessImportBatchRequest(Zeze.Builtin.Dbh2.ImportBatch r) throws Exception;
    protected abstract long ProcessActivateBucketRequest(Zeze.Builtin.Dbh2.ActivateBucket r) throws Exception;
    protected abstract long ProcessGetRequest(Zeze.Builtin.Dbh2.Get r) throws Exception;
    protected abstract long ProcessPrepareBatchRequest(Zeze.Builtin.Dbh2.PrepareBatch r) throws Exception;
    protected abstract long ProcessCommitBatchRequest(Zeze.Builtin.Dbh2.CommitBatch r) throws Exception;
    protected abstract long ProcessUndoBatchRequest(Zeze.Builtin.Dbh2.UndoBatch r) throws Exception;
    protected abstract long ProcessWalkRequest(Zeze.Builtin.Dbh2.Walk r) throws Exception;
    protected abstract long ProcessWalkKeyRequest(Zeze.Builtin.Dbh2.WalkKey r) throws Exception;
}
