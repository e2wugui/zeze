// auto-generated @formatter:off
package Game.Timer;

import Zeze.Transaction.TableReadOnly;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "RedundantSuppression", "RedundantThrows", "SameReturnValue"})
public abstract class AbstractModule implements Zeze.IModule {
    public static final int ModuleId = 11;
    public static final String ModuleName = "Timer";
    public static final String ModuleFullName = "Game.Timer";
    public static final Zeze.Schema.ModuleDef SCHEMA = Zeze.Schema.module(ModuleFullName)
            .table(Game.Timer.tIndexs.class)
            .table(Game.Timer.tNodeRoot.class)
            .table(Game.Timer.tNodes.class)
            .extend(Zeze.Builtin.Timer.TimerCustomData.class, Zeze.Builtin.Provider.BKick.class)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    protected final Game.Timer.tIndexs _tIndexs;
    protected final Game.Timer.tNodeRoot _tNodeRoot;
    protected final Game.Timer.tNodes _tNodes;

    public final Game.App App;

    public TableReadOnly<Long, Game.Timer.BIndex, Game.Timer.BIndexReadOnly> getTIndexsReadOnly() {
        return _tIndexs;
    }

    public TableReadOnly<Integer, Game.Timer.BNodeRoot, Game.Timer.BNodeRootReadOnly> getTNodeRootReadOnly() {
        return _tNodeRoot;
    }

    public TableReadOnly<Long, Game.Timer.BNode, Game.Timer.BNodeReadOnly> getTNodesReadOnly() {
        return _tNodes;
    }

    public AbstractModule(Game.App app) {
        _tIndexs = new Game.Timer.tIndexs();
        _tNodeRoot = new Game.Timer.tNodeRoot();
        _tNodes = new Game.Timer.tNodes();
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
