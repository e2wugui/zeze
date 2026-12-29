// auto-generated @formatter:off
package Game.LongSet;

import Zeze.Transaction.TableReadOnly;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "RedundantSuppression", "RedundantThrows", "SameReturnValue"})
public abstract class AbstractModule implements Zeze.IModule {
    public static final int ModuleId = 12;
    public static final String ModuleName = "LongSet";
    public static final String ModuleFullName = "Game.LongSet";
    public static final Zeze.Schema.ModuleDef SCHEMA = Zeze.Schema.module(ModuleFullName)
            .table(Game.LongSet.tIndexs.class)
            .table(Game.LongSet.tNodeRoot.class)
            .table(Game.LongSet.tNodes.class)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    protected final Game.LongSet.tIndexs _tIndexs;
    protected final Game.LongSet.tNodeRoot _tNodeRoot;
    protected final Game.LongSet.tNodes _tNodes;

    public final Game.App App;

    public TableReadOnly<String, Game.LongSet.BNodeId, Game.LongSet.BNodeIdReadOnly> getTIndexsReadOnly() {
        return _tIndexs;
    }

    public TableReadOnly<String, Game.LongSet.BNodeRoot, Game.LongSet.BNodeRootReadOnly> getTNodeRootReadOnly() {
        return _tNodeRoot;
    }

    public TableReadOnly<Long, Game.LongSet.BNode, Game.LongSet.BNodeReadOnly> getTNodesReadOnly() {
        return _tNodes;
    }

    public AbstractModule(Game.App app) {
        _tIndexs = new Game.LongSet.tIndexs();
        _tNodeRoot = new Game.LongSet.tNodeRoot();
        _tNodes = new Game.LongSet.tNodes();
        App = app;
        if (app != null)
            Register();
    }

    @Override
    public void Register() {
        // register protocol factory and handles
        // register table
        if (App.Zeze != null) {
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tIndexs.getName()).getDatabaseName(), _tIndexs);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tNodeRoot.getName()).getDatabaseName(), _tNodeRoot);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tNodes.getName()).getDatabaseName(), _tNodes);
        }
        // register servlet
    }

    @Override
    public void UnRegister() {
        // unregister protocol factory and handles
        // unregister table
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tIndexs.getName()).getDatabaseName(), _tIndexs);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tNodeRoot.getName()).getDatabaseName(), _tNodeRoot);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tNodes.getName()).getDatabaseName(), _tNodes);
        // unregister servlet
    }
}
