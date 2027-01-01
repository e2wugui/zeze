// auto-generated @formatter:off
package rocksdynamic.Fixture;

public abstract class AbstractDynamicFixture implements Zeze.IModule {
    public static final int ModuleId = 102;
    public static final String ModuleName = "DynamicFixture";
    public static final String ModuleFullName = "rocksdynamic.Fixture.DynamicFixture";
    public static final Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module().build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    public void RegisterProtocols(Zeze.Net.Service service) {
    }

    public static void UnRegisterProtocols(Zeze.Net.Service service) {
    }

    public void RegisterZezeTables(Zeze.Application zeze) {
    }

    public void UnRegisterZezeTables(Zeze.Application zeze) {
    }

    public static void RegisterRocksTables(Zeze.Raft.RocksRaft.Rocks rocks) {
        rocks.registerTableTemplate("DynamicValues", int.class, rocksdynamic.Fixture.Value.class);
        rocksdynamic.Fixture.Value.registerDynamicFields();
        rocksdynamic.Fixture.Nested.registerDynamicFields();
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogList1<>(Integer.class));
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogList1<>(Long.class));
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogList2<>(rocksdynamic.Fixture.Quantity.class));
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogMap2<>(Integer.class, rocksdynamic.Fixture.Quantity.class));
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogSortedMap2<>(Integer.class, rocksdynamic.Fixture.Quantity.class));
        Zeze.Raft.RocksRaft.Rocks.registerLog(() -> new Zeze.Raft.RocksRaft.LogSortedMap1<>(Integer.class, Long.class));
    }
}
