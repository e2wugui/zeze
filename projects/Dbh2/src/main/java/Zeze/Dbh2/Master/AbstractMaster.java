// auto-generated @formatter:off
package Zeze.Dbh2.Master;

public abstract class AbstractMaster implements Zeze.IModule {
    public static final int ModuleId = 11027;
    public static final String ModuleName = "Master";
    public static final String ModuleFullName = "Zeze.Dbh2.Master.Master";
    public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module().build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }
    @Override public boolean isBuiltin() { return true; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    public static final int eDatabaseNotFound = 1;
    public static final int eTableNotFound = 2;
    public static final int eTableIsNew = 3;
    public static final int eManagerNotFound = 4;
    public static final int eTooFewManager = 5;
    public static final int eEpochMismatch = 6;
    public static final int eMigrationActive = 7;
    public static final int eMigrationNotFound = 8;
    public static final int eNoBalanceBenefit = 9;
    public static final int eMigrationInProgress = 1;
    public static final int eMigrationCommitted = 2;
    public static final int eMigrationAborted = 3;

    public void RegisterProtocols(Zeze.Net.Service service) {
        var _reflect = new Zeze.Util.Reflect(getClass());
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.GetBuckets.class, Zeze.Builtin.Dbh2.Master.GetBuckets.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.GetBuckets::new;
            factoryHandle.Handle = this::ProcessGetBucketsRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessGetBucketsRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessGetBucketsRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363118214025L, factoryHandle); // 11027, -1781126263
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.CreateDatabase.class, Zeze.Builtin.Dbh2.Master.CreateDatabase.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.CreateDatabase::new;
            factoryHandle.Handle = this::ProcessCreateDatabaseRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCreateDatabaseRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCreateDatabaseRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361973054464L, factoryHandle); // 11027, 1368681472
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.CreateTable.class, Zeze.Builtin.Dbh2.Master.CreateTable.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.CreateTable::new;
            factoryHandle.Handle = this::ProcessCreateTableRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCreateTableRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCreateTableRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363344664675L, factoryHandle); // 11027, -1554675613
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.CreateBucket.class, Zeze.Builtin.Dbh2.Master.CreateBucket.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.CreateBucket::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCreateBucketResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCreateBucketResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364327162209L, factoryHandle); // 11027, -572178079
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.DestroyBucket.class, Zeze.Builtin.Dbh2.Master.DestroyBucket.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.DestroyBucket::new;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessDestroyBucketResponse", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessDestroyBucketResponse", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364135315790L, factoryHandle); // 11027, -764024498
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.BeginMigration.class, Zeze.Builtin.Dbh2.Master.BeginMigration.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.BeginMigration::new;
            factoryHandle.Handle = this::ProcessBeginMigrationRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessBeginMigrationRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessBeginMigrationRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361794299554L, factoryHandle); // 11027, 1189926562
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.CommitMigration.class, Zeze.Builtin.Dbh2.Master.CommitMigration.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.CommitMigration::new;
            factoryHandle.Handle = this::ProcessCommitMigrationRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCommitMigrationRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCommitMigrationRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361218105847L, factoryHandle); // 11027, 613732855
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.AbortMigration.class, Zeze.Builtin.Dbh2.Master.AbortMigration.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.AbortMigration::new;
            factoryHandle.Handle = this::ProcessAbortMigrationRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessAbortMigrationRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessAbortMigrationRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361520175787L, factoryHandle); // 11027, 915802795
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.QueryMigration.class, Zeze.Builtin.Dbh2.Master.QueryMigration.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.QueryMigration::new;
            factoryHandle.Handle = this::ProcessQueryMigrationRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessQueryMigrationRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessQueryMigrationRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361562688217L, factoryHandle); // 11027, 958315225
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.Register.class, Zeze.Builtin.Dbh2.Master.Register.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.Register::new;
            factoryHandle.Handle = this::ProcessRegisterRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessRegisterRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessRegisterRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364347310157L, factoryHandle); // 11027, -552030131
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.SetDbh2Ready.class, Zeze.Builtin.Dbh2.Master.SetDbh2Ready.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.SetDbh2Ready::new;
            factoryHandle.Handle = this::ProcessSetDbh2ReadyRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessSetDbh2ReadyRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessSetDbh2ReadyRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47362692171977L, factoryHandle); // 11027, 2087798985
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.ReportLoad.class, Zeze.Builtin.Dbh2.Master.ReportLoad.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.ReportLoad::new;
            factoryHandle.Handle = this::ProcessReportLoadRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessReportLoadRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessReportLoadRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363711595808L, factoryHandle); // 11027, -1187744480
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.ReportBucketCount.class, Zeze.Builtin.Dbh2.Master.ReportBucketCount.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.ReportBucketCount::new;
            factoryHandle.Handle = this::ProcessReportBucketCountRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessReportBucketCountRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessReportBucketCountRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47360684865688L, factoryHandle); // 11027, 80492696
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.CheckFreeManager.class, Zeze.Builtin.Dbh2.Master.CheckFreeManager.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.CheckFreeManager::new;
            factoryHandle.Handle = this::ProcessCheckFreeManagerRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessCheckFreeManagerRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessCheckFreeManagerRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364210591783L, factoryHandle); // 11027, -688748505
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.RegisterCommitServer.class, Zeze.Builtin.Dbh2.Master.RegisterCommitServer.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.RegisterCommitServer::new;
            factoryHandle.Handle = this::ProcessRegisterCommitServerRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessRegisterCommitServerRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessRegisterCommitServerRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364392273610L, factoryHandle); // 11027, -507066678
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.SubscribeCommitServers.class, Zeze.Builtin.Dbh2.Master.SubscribeCommitServers.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.SubscribeCommitServers::new;
            factoryHandle.Handle = this::ProcessSubscribeCommitServersRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessSubscribeCommitServersRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessSubscribeCommitServersRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47364463003366L, factoryHandle); // 11027, -436336922
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.SetInUse.class, Zeze.Builtin.Dbh2.Master.SetInUse.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.SetInUse::new;
            factoryHandle.Handle = this::ProcessSetInUseRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessSetInUseRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessSetInUseRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47360856379529L, factoryHandle); // 11027, 252006537
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.ClearInUse.class, Zeze.Builtin.Dbh2.Master.ClearInUse.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.ClearInUse::new;
            factoryHandle.Handle = this::ProcessClearInUseRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessClearInUseRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessClearInUseRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363354868451L, factoryHandle); // 11027, -1544471837
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion.class, Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion::new;
            factoryHandle.Handle = this::ProcessSaveDataWithSameVersionRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessSaveDataWithSameVersionRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessSaveDataWithSameVersionRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363401603908L, factoryHandle); // 11027, -1497736380
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.GetDataWithVersion.class, Zeze.Builtin.Dbh2.Master.GetDataWithVersion.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.GetDataWithVersion::new;
            factoryHandle.Handle = this::ProcessGetDataWithVersionRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessGetDataWithVersionRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessGetDataWithVersionRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47361193774107L, factoryHandle); // 11027, 589401115
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.TryLock.class, Zeze.Builtin.Dbh2.Master.TryLock.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.TryLock::new;
            factoryHandle.Handle = this::ProcessTryLockRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessTryLockRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessTryLockRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47363396832137L, factoryHandle); // 11027, -1502508151
        }
        {
            var factoryHandle = new Zeze.Net.Service.ProtocolFactoryHandle<>(Zeze.Builtin.Dbh2.Master.UnLock.class, Zeze.Builtin.Dbh2.Master.UnLock.TypeId_);
            factoryHandle.Factory = Zeze.Builtin.Dbh2.Master.UnLock::new;
            factoryHandle.Handle = this::ProcessUnLockRequest;
            factoryHandle.Level = _reflect.getTransactionLevel("ProcessUnLockRequest", Zeze.Transaction.TransactionLevel.None);
            factoryHandle.Mode = _reflect.getDispatchMode("ProcessUnLockRequest", Zeze.Transaction.DispatchMode.Normal);
            service.AddFactoryHandle(47362815788753L, factoryHandle); // 11027, -2083551535
        }
    }

    public static void UnRegisterProtocols(Zeze.Net.Service service) {
        service.getFactorys().remove(47363118214025L);
        service.getFactorys().remove(47361973054464L);
        service.getFactorys().remove(47363344664675L);
        service.getFactorys().remove(47364327162209L);
        service.getFactorys().remove(47364135315790L);
        service.getFactorys().remove(47361794299554L);
        service.getFactorys().remove(47361218105847L);
        service.getFactorys().remove(47361520175787L);
        service.getFactorys().remove(47361562688217L);
        service.getFactorys().remove(47364347310157L);
        service.getFactorys().remove(47362692171977L);
        service.getFactorys().remove(47363711595808L);
        service.getFactorys().remove(47360684865688L);
        service.getFactorys().remove(47364210591783L);
        service.getFactorys().remove(47364392273610L);
        service.getFactorys().remove(47364463003366L);
        service.getFactorys().remove(47360856379529L);
        service.getFactorys().remove(47363354868451L);
        service.getFactorys().remove(47363401603908L);
        service.getFactorys().remove(47361193774107L);
        service.getFactorys().remove(47363396832137L);
        service.getFactorys().remove(47362815788753L);
    }

    public void RegisterZezeTables(Zeze.Application zeze) {
    }

    public void UnRegisterZezeTables(Zeze.Application zeze) {
    }

    public static void RegisterRocksTables(Zeze.Raft.RocksRaft.Rocks rocks) {
    }

    protected abstract long ProcessGetBucketsRequest(Zeze.Builtin.Dbh2.Master.GetBuckets r) throws Exception;
    protected abstract long ProcessCreateDatabaseRequest(Zeze.Builtin.Dbh2.Master.CreateDatabase r) throws Exception;
    protected abstract long ProcessCreateTableRequest(Zeze.Builtin.Dbh2.Master.CreateTable r) throws Exception;
    protected abstract long ProcessBeginMigrationRequest(Zeze.Builtin.Dbh2.Master.BeginMigration r) throws Exception;
    protected abstract long ProcessCommitMigrationRequest(Zeze.Builtin.Dbh2.Master.CommitMigration r) throws Exception;
    protected abstract long ProcessAbortMigrationRequest(Zeze.Builtin.Dbh2.Master.AbortMigration r) throws Exception;
    protected abstract long ProcessQueryMigrationRequest(Zeze.Builtin.Dbh2.Master.QueryMigration r) throws Exception;
    protected abstract long ProcessRegisterRequest(Zeze.Builtin.Dbh2.Master.Register r) throws Exception;
    protected abstract long ProcessSetDbh2ReadyRequest(Zeze.Builtin.Dbh2.Master.SetDbh2Ready r) throws Exception;
    protected abstract long ProcessReportLoadRequest(Zeze.Builtin.Dbh2.Master.ReportLoad r) throws Exception;
    protected abstract long ProcessReportBucketCountRequest(Zeze.Builtin.Dbh2.Master.ReportBucketCount r) throws Exception;
    protected abstract long ProcessCheckFreeManagerRequest(Zeze.Builtin.Dbh2.Master.CheckFreeManager r) throws Exception;
    protected abstract long ProcessRegisterCommitServerRequest(Zeze.Builtin.Dbh2.Master.RegisterCommitServer r) throws Exception;
    protected abstract long ProcessSubscribeCommitServersRequest(Zeze.Builtin.Dbh2.Master.SubscribeCommitServers r) throws Exception;
    protected abstract long ProcessSetInUseRequest(Zeze.Builtin.Dbh2.Master.SetInUse r) throws Exception;
    protected abstract long ProcessClearInUseRequest(Zeze.Builtin.Dbh2.Master.ClearInUse r) throws Exception;
    protected abstract long ProcessSaveDataWithSameVersionRequest(Zeze.Builtin.Dbh2.Master.SaveDataWithSameVersion r) throws Exception;
    protected abstract long ProcessGetDataWithVersionRequest(Zeze.Builtin.Dbh2.Master.GetDataWithVersion r) throws Exception;
    protected abstract long ProcessTryLockRequest(Zeze.Builtin.Dbh2.Master.TryLock r) throws Exception;
    protected abstract long ProcessUnLockRequest(Zeze.Builtin.Dbh2.Master.UnLock r) throws Exception;
}
