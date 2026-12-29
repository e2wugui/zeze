// auto-generated @formatter:off
package demo.Game;

import Zeze.Transaction.TableReadOnly;

/*
L2 场景（L2_MmoGameSim）新一代 MMO 性能准星的多表持久世界 schema（~4~8 KB/角色）：
	     保留 BItem 字段 ID 1..6 兼容既有 GTable 单测。房间战斗状态机仍在纯内存（BattleRoom）。
*/
@SuppressWarnings({"ConstantConditions", "ConstantValue", "RedundantSuppression", "RedundantThrows", "SameReturnValue"})
public abstract class AbstractModule implements Zeze.IModule {
    public static final int ModuleId = 5;
    public static final String ModuleName = "Game";
    public static final String ModuleFullName = "demo.Game";
    public static final Zeze.Schema.ModuleDef SCHEMA = Zeze.Schema.module(ModuleFullName)
            .table(demo.Game.tAuctionOrder.class)
            .table(demo.Game.tAuctionShard.class)
            .table(demo.Game.tGuild.class)
            .table(demo.Game.tMail.class)
            .table(demo.Game.tRole.class)
            .table(demo.Game.tRoleBag.class)
            .table(demo.Game.tRoleQuest.class)
            .table(demo.Game.tRoleSocial.class)
            .extend(Zeze.Builtin.Timer.TimerCustomData.class, demo.Game.BTimerPayload.class)
            .extend(Zeze.Builtin.Collections.Queue.QueueValue.class, demo.Game.BLogEntry.class)
            .extend(Zeze.Builtin.Collections.LinkedMap.LinkedMapValue.class, demo.Game.BMail.class)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    protected final demo.Game.tAuctionOrder _tAuctionOrder;
    protected final demo.Game.tAuctionShard _tAuctionShard;
    protected final demo.Game.tGuild _tGuild;
    protected final demo.Game.tMail _tMail;
    protected final demo.Game.tRole _tRole;
    protected final demo.Game.tRoleBag _tRoleBag;
    protected final demo.Game.tRoleQuest _tRoleQuest;
    protected final demo.Game.tRoleSocial _tRoleSocial;
    protected final demo.Game.tSession _tSession;

    public final demo.App App;

    public TableReadOnly<Long, demo.Game.BAuctionOrder, demo.Game.BAuctionOrderReadOnly> getTAuctionOrderReadOnly() {
        return _tAuctionOrder;
    }

    public TableReadOnly<Integer, demo.Game.BAuctionShard, demo.Game.BAuctionShardReadOnly> getTAuctionShardReadOnly() {
        return _tAuctionShard;
    }

    public TableReadOnly<Long, demo.Game.BGuild, demo.Game.BGuildReadOnly> getTGuildReadOnly() {
        return _tGuild;
    }

    public TableReadOnly<Long, demo.Game.BMail, demo.Game.BMailReadOnly> getTMailReadOnly() {
        return _tMail;
    }

    public TableReadOnly<Long, demo.Game.BRole, demo.Game.BRoleReadOnly> getTRoleReadOnly() {
        return _tRole;
    }

    public TableReadOnly<Long, demo.Game.BRoleBag, demo.Game.BRoleBagReadOnly> getTRoleBagReadOnly() {
        return _tRoleBag;
    }

    public TableReadOnly<Long, demo.Game.BRoleQuest, demo.Game.BRoleQuestReadOnly> getTRoleQuestReadOnly() {
        return _tRoleQuest;
    }

    public TableReadOnly<Long, demo.Game.BRoleSocial, demo.Game.BRoleSocialReadOnly> getTRoleSocialReadOnly() {
        return _tRoleSocial;
    }

    public TableReadOnly<Long, demo.Game.BSession, demo.Game.BSessionReadOnly> getTSessionReadOnly() {
        return _tSession;
    }

    public AbstractModule(demo.App app) {
        _tAuctionOrder = new demo.Game.tAuctionOrder();
        _tAuctionShard = new demo.Game.tAuctionShard();
        _tGuild = new demo.Game.tGuild();
        _tMail = new demo.Game.tMail();
        _tRole = new demo.Game.tRole();
        _tRoleBag = new demo.Game.tRoleBag();
        _tRoleQuest = new demo.Game.tRoleQuest();
        _tRoleSocial = new demo.Game.tRoleSocial();
        _tSession = new demo.Game.tSession();
        App = app;
        if (app != null)
            Register();
    }

    @Override
    public void Register() {
        // register protocol factory and handles
        // register table
        if (App.Zeze != null) {
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tAuctionOrder.getName()).getDatabaseName(), _tAuctionOrder);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tAuctionShard.getName()).getDatabaseName(), _tAuctionShard);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tGuild.getName()).getDatabaseName(), _tGuild);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tMail.getName()).getDatabaseName(), _tMail);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tRole.getName()).getDatabaseName(), _tRole);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tRoleBag.getName()).getDatabaseName(), _tRoleBag);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tRoleQuest.getName()).getDatabaseName(), _tRoleQuest);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tRoleSocial.getName()).getDatabaseName(), _tRoleSocial);
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tSession.getName()).getDatabaseName(), _tSession);
        }
        // register servlet
    }

    @Override
    public void UnRegister() {
        // unregister protocol factory and handles
        // unregister table
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tAuctionOrder.getName()).getDatabaseName(), _tAuctionOrder);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tAuctionShard.getName()).getDatabaseName(), _tAuctionShard);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tGuild.getName()).getDatabaseName(), _tGuild);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tMail.getName()).getDatabaseName(), _tMail);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tRole.getName()).getDatabaseName(), _tRole);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tRoleBag.getName()).getDatabaseName(), _tRoleBag);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tRoleQuest.getName()).getDatabaseName(), _tRoleQuest);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tRoleSocial.getName()).getDatabaseName(), _tRoleSocial);
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tSession.getName()).getDatabaseName(), _tSession);
        // unregister servlet
    }
}
