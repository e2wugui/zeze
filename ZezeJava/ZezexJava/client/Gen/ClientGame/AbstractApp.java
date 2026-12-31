// auto-generated @formatter:off
package ClientGame;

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
        public final ClientGame.ClientService ClientService;

        public Core() throws Exception {
            this(null);
        }

        public Core(Zeze.@Nullable Config config) throws Exception {
            this.Zeze = new Zeze.Application("client", config);
            try {
                this.ClientService = new ClientGame.ClientService(this.Zeze);
            } catch (Throwable e) {
                this.Zeze.closeUninitialized(e);
                throw e;
            }
        }
    }

    public final Zeze.Application Zeze;

    public final ClientGame.ClientService ClientService;

    public final Zeze.Builtin.Game.Online.ModuleOnline Zeze_Builtin_Game_Online;
    public final Zeze.Builtin.Game.Bag.ModuleBag Zeze_Builtin_Game_Bag;
    public final Zeze.Builtin.LinkdBase.ModuleLinkdBase Zeze_Builtin_LinkdBase;
    public final ClientZezex.Linkd.ModuleLinkd ClientZezex_Linkd;
    public final ClientGame.Login.ModuleLogin ClientGame_Login;
    public final ClientGame.Fight.ModuleFight ClientGame_Fight;
    public final ClientGame.Equip.ModuleEquip ClientGame_Equip;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this(new Core(config));
    }

    protected AbstractApp(Core core) throws Exception {
        this.Zeze = core.Zeze;
        this.ClientService = core.ClientService;
        try {
            this.Zeze.initialize(this);
            var _modules_ = createModules(moduleClasses());
            this.Zeze_Builtin_Game_Online = (Zeze.Builtin.Game.Online.ModuleOnline)_modules_[0];
            this.Zeze_Builtin_Game_Bag = (Zeze.Builtin.Game.Bag.ModuleBag)_modules_[1];
            this.Zeze_Builtin_LinkdBase = (Zeze.Builtin.LinkdBase.ModuleLinkdBase)_modules_[2];
            this.ClientZezex_Linkd = (ClientZezex.Linkd.ModuleLinkd)_modules_[3];
            this.ClientGame_Login = (ClientGame.Login.ModuleLogin)_modules_[4];
            this.ClientGame_Fight = (ClientGame.Fight.ModuleFight)_modules_[5];
            this.ClientGame_Equip = (ClientGame.Equip.ModuleEquip)_modules_[6];
        } catch (Throwable e) {
            rollbackUninitialized(e);
            throw e;
        }
    }

    protected static App assemble(App app) throws Exception {
        app.initializeModules(app.Zeze_Builtin_Game_Online, app.Zeze_Builtin_Game_Bag, app.Zeze_Builtin_LinkdBase, app.ClientZezex_Linkd, app.ClientGame_Login, app.ClientGame_Fight, app.ClientGame_Equip);
        return app;
    }

    @Override
    public final Zeze.Application getZeze() {
        return Zeze;
    }

    public static Class<?>[] moduleClasses() {
        return new Class<?>[] {
            Zeze.Builtin.Game.Online.ModuleOnline.class,
            Zeze.Builtin.Game.Bag.ModuleBag.class,
            Zeze.Builtin.LinkdBase.ModuleLinkdBase.class,
            ClientZezex.Linkd.ModuleLinkd.class,
            ClientGame.Login.ModuleLogin.class,
            ClientGame.Fight.ModuleFight.class,
            ClientGame.Equip.ModuleEquip.class,
        };
    }

    protected final void startModules() throws Exception {
        var app = (App)this;
        startComponent(() -> Zeze_Builtin_Game_Online.Start(app), () -> Zeze_Builtin_Game_Online.Stop(app));
        startComponent(() -> Zeze_Builtin_Game_Bag.Start(app), () -> Zeze_Builtin_Game_Bag.Stop(app));
        startComponent(() -> Zeze_Builtin_LinkdBase.Start(app), () -> Zeze_Builtin_LinkdBase.Stop(app));
        startComponent(() -> ClientZezex_Linkd.Start(app), () -> ClientZezex_Linkd.Stop(app));
        startComponent(() -> ClientGame_Login.Start(app), () -> ClientGame_Login.Stop(app));
        startComponent(() -> ClientGame_Fight.Start(app), () -> ClientGame_Fight.Stop(app));
        startComponent(() -> ClientGame_Equip.Start(app), () -> ClientGame_Equip.Stop(app));
    }

    @Override
    public void startLastModules() throws Exception {
        lock();
        try {
            Zeze_Builtin_Game_Online.StartLast();
            Zeze_Builtin_Game_Bag.StartLast();
            Zeze_Builtin_LinkdBase.StartLast();
            ClientZezex_Linkd.StartLast();
            ClientGame_Login.StartLast();
            ClientGame_Fight.StartLast();
            ClientGame_Equip.StartLast();
        } finally {
            unlock();
        }
    }

    public final void stopBeforeModules() throws Exception {
        runBeforeStop(
                ClientGame_Equip::StopBefore,
                ClientGame_Fight::StopBefore,
                ClientGame_Login::StopBefore,
                ClientZezex_Linkd::StopBefore,
                Zeze_Builtin_LinkdBase::StopBefore,
                Zeze_Builtin_Game_Bag::StopBefore,
                Zeze_Builtin_Game_Online::StopBefore);
    }

    protected final void startService() throws Exception {
        startComponent(ClientService::start, ClientService::stop);
    }
}
