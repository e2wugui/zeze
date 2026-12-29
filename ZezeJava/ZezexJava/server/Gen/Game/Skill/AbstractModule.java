// auto-generated @formatter:off
package Game.Skill;

import Zeze.Transaction.TableReadOnly;

@SuppressWarnings({"ConstantConditions", "ConstantValue", "RedundantSuppression", "RedundantThrows", "SameReturnValue"})
public abstract class AbstractModule implements Zeze.IModule {
    public static final int ModuleId = 5;
    public static final String ModuleName = "Skill";
    public static final String ModuleFullName = "Game.Skill";
    public static final Zeze.Schema.ModuleDef SCHEMA = Zeze.Schema.module(ModuleFullName)
            .table(Game.Skill.tskills.class)
            .build();

    @Override public int getId() { return ModuleId; }
    @Override public String getName() { return ModuleName; }
    @Override public String getFullName() { return ModuleFullName; }

    private transient final java.util.concurrent.locks.ReentrantLock __thisLock = new java.util.concurrent.locks.ReentrantLock();
    @Override public void lock() { __thisLock.lock(); }
    @Override public void unlock() { __thisLock.unlock(); }
    @Override public java.util.concurrent.locks.Lock getLock() { return __thisLock; }

    protected final Game.Skill.tskills _tskills;

    public final Game.App App;

    public TableReadOnly<Long, Game.Skill.BSkills, Game.Skill.BSkillsReadOnly> getTskillsReadOnly() {
        return _tskills;
    }

    public AbstractModule(Game.App app) {
        _tskills = new Game.Skill.tskills();
        App = app;
        if (app != null)
            Register();
    }

    @Override
    public void Register() {
        // register protocol factory and handles
        // register table
        if (App.Zeze != null) {
            App.Zeze.addTable(App.Zeze.getConfig().getTableConf(_tskills.getName()).getDatabaseName(), _tskills);
        }
        // register servlet
    }

    @Override
    public void UnRegister() {
        // unregister protocol factory and handles
        // unregister table
        App.Zeze.removeTable(App.Zeze.getConfig().getTableConf(_tskills.getName()).getDatabaseName(), _tskills);
        // unregister servlet
    }
}
