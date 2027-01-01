// auto-generated @formatter:off
package Zeze.Component;

public abstract class AbstractSafeBatch implements Zeze.IModule {
    public static final int ModuleId = 11044;
    public static final String ModuleName = "SafeBatch";
    public static final String ModuleFullName = "Zeze.Component.SafeBatch";
    public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module()
            .extend(Zeze.Builtin.Timer.TimerCustomData.REGISTRY, Zeze.Builtin.SafeBatch.BBatch.SCHEMA)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    public static final int eWorkerTable = 0;
    public static final int eWorkerSortedMap = 1;
    public static final int eWorkerList = 2;

    public void RegisterProtocols(Zeze.Net.Service service) {
    }

    public static void UnRegisterProtocols(Zeze.Net.Service service) {
    }

    public void RegisterZezeTables(Zeze.Application zeze) {
    }

    public void UnRegisterZezeTables(Zeze.Application zeze) {
    }

    public static void RegisterRocksTables(Zeze.Raft.RocksRaft.Rocks rocks) {
    }
}
