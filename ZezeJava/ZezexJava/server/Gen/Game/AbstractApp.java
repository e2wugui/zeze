// auto-generated @formatter:off
package Game;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
    @FunctionalInterface
    protected interface Factory {
        App build(Core core) throws Exception;
    }

    protected static App createApp(Zeze.@Nullable Config config, Factory factory) throws Exception {
        var core = new Core(config);
        try {
            return assemble(factory.build(core));
        } catch (Throwable failure) {
            core.Zeze.closeUninitialized(failure);
            throw failure;
        }
    }

    public static final class Core {
        public final Zeze.Application Zeze;
        public final Game.Server Server;
        public final Game.ServerDirect ServerDirect;

        public Core() throws Exception {
            this(null);
        }

        public Core(Zeze.@Nullable Config config) throws Exception {
            this.Zeze = new Zeze.Application("server", config);
            try {
                this.Server = new Game.Server(this.Zeze);
                this.ServerDirect = new Game.ServerDirect(this.Zeze);
            } catch (Throwable e) {
                this.Zeze.closeUninitialized(e);
                throw e;
            }
        }
    }

    public final Zeze.Application Zeze;

    public final Game.Server Server;
    public final Game.ServerDirect ServerDirect;

    public final Game.Login.ModuleLogin Game_Login;
    public final Game.Item.ModuleItem Game_Item;
    public final Game.Fight.ModuleFight Game_Fight;
    public final Game.Skill.ModuleSkill Game_Skill;
    public final Game.Buf.ModuleBuf Game_Buf;
    public final Game.Equip.ModuleEquip Game_Equip;
    public final Game.Map.ModuleMap Game_Map;
    public final Game.Rank.ModuleRank Game_Rank;
    public final Game.Timer.ModuleTimer Game_Timer;
    public final Game.LongSet.ModuleLongSet Game_LongSet;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this(new Core(config));
    }

    protected AbstractApp(Core core) throws Exception {
        this.Zeze = core.Zeze;
        this.Server = core.Server;
        this.ServerDirect = core.ServerDirect;
        try {
            this.Zeze.initialize(this);
            var _modules_ = createModules(moduleClasses());
            this.Game_Login = (Game.Login.ModuleLogin)_modules_[0];
            this.Game_Item = (Game.Item.ModuleItem)_modules_[1];
            this.Game_Fight = (Game.Fight.ModuleFight)_modules_[2];
            this.Game_Skill = (Game.Skill.ModuleSkill)_modules_[3];
            this.Game_Buf = (Game.Buf.ModuleBuf)_modules_[4];
            this.Game_Equip = (Game.Equip.ModuleEquip)_modules_[5];
            this.Game_Map = (Game.Map.ModuleMap)_modules_[6];
            this.Game_Rank = (Game.Rank.ModuleRank)_modules_[7];
            this.Game_Timer = (Game.Timer.ModuleTimer)_modules_[8];
            this.Game_LongSet = (Game.LongSet.ModuleLongSet)_modules_[9];
        } catch (Throwable e) {
            rollbackUninitialized(e);
            throw e;
        }
    }

    protected static App assemble(App app) throws Exception {
        app.initializeModules(app.Game_Login, app.Game_Item, app.Game_Fight, app.Game_Skill, app.Game_Buf, app.Game_Equip, app.Game_Map, app.Game_Rank, app.Game_Timer, app.Game_LongSet);
        return app;
    }

    @Override
    public final Zeze.Application getZeze() {
        return Zeze;
    }

    public static Class<?>[] moduleClasses() {
        return new Class<?>[] {
            Game.Login.ModuleLogin.class,
            Game.Item.ModuleItem.class,
            Game.Fight.ModuleFight.class,
            Game.Skill.ModuleSkill.class,
            Game.Buf.ModuleBuf.class,
            Game.Equip.ModuleEquip.class,
            Game.Map.ModuleMap.class,
            Game.Rank.ModuleRank.class,
            Game.Timer.ModuleTimer.class,
            Game.LongSet.ModuleLongSet.class,
        };
    }

    protected final void startModules() throws Exception {
        var app = (App)this;
        startComponent(() -> Game_Login.Start(app), () -> Game_Login.Stop(app));
        startComponent(() -> Game_Item.Start(app), () -> Game_Item.Stop(app));
        startComponent(() -> Game_Fight.Start(app), () -> Game_Fight.Stop(app));
        startComponent(() -> Game_Skill.Start(app), () -> Game_Skill.Stop(app));
        startComponent(() -> Game_Buf.Start(app), () -> Game_Buf.Stop(app));
        startComponent(() -> Game_Equip.Start(app), () -> Game_Equip.Stop(app));
        startComponent(() -> Game_Map.Start(app), () -> Game_Map.Stop(app));
        startComponent(() -> Game_Rank.Start(app), () -> Game_Rank.Stop(app));
        startComponent(() -> Game_Timer.Start(app), () -> Game_Timer.Stop(app));
        startComponent(() -> Game_LongSet.Start(app), () -> Game_LongSet.Stop(app));
    }

    @Override
    public void startLastModules() throws Exception {
        lock();
        try {
            Game_Login.StartLast();
            Game_Item.StartLast();
            Game_Fight.StartLast();
            Game_Skill.StartLast();
            Game_Buf.StartLast();
            Game_Equip.StartLast();
            Game_Map.StartLast();
            Game_Rank.StartLast();
            Game_Timer.StartLast();
            Game_LongSet.StartLast();
        } finally {
            unlock();
        }
    }

    public final void stopBeforeModules() throws Exception {
        runBeforeStop(
                Game_LongSet::StopBefore,
                Game_Timer::StopBefore,
                Game_Rank::StopBefore,
                Game_Map::StopBefore,
                Game_Equip::StopBefore,
                Game_Buf::StopBefore,
                Game_Skill::StopBefore,
                Game_Fight::StopBefore,
                Game_Item::StopBefore,
                Game_Login::StopBefore);
    }

    protected final void startService() throws Exception {
        startComponent(Server::start, Server::stop);
        startComponent(ServerDirect::start, ServerDirect::stop);
    }
}
