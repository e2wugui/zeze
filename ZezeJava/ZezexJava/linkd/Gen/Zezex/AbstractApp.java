// auto-generated @formatter:off
package Zezex;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.ManagedApp {
    @FunctionalInterface
    public interface PreModuleInit {
        void init(App app) throws Exception;
    }

    public static final class Core {
        public final Zeze.Application Zeze;
        public final Zezex.LinkdService LinkdService;
        public final Zezex.ProviderService ProviderService;

        public Core() throws Exception {
            this(null);
        }

        public Core(Zeze.@Nullable Config config) throws Exception {
            this.Zeze = new Zeze.Application("linkd", config);
            try {
                this.LinkdService = new Zezex.LinkdService(this.Zeze);
                this.ProviderService = new Zezex.ProviderService(this.Zeze);
            } catch (Throwable e) {
                this.Zeze.closeUninitialized(e);
                throw e;
            }
        }
    }

    public final Zeze.Application Zeze;

    public final Zezex.LinkdService LinkdService;
    public final Zezex.ProviderService ProviderService;

    public final Zezex.Linkd.ModuleLinkd Zezex_Linkd;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this(new Core(config), null, null);
    }

    protected AbstractApp(Core core) throws Exception {
        this(core, null, null);
    }

    protected AbstractApp(Core core, Zeze.Netty.@Nullable HttpServer httpServer, @Nullable PreModuleInit beforeCreateModules) throws Exception {
        super(httpServer);
        this.Zeze = core.Zeze;
        this.LinkdService = core.LinkdService;
        this.ProviderService = core.ProviderService;
        try {
            this.Zeze.initialize(this);
            if (beforeCreateModules != null)
                beforeCreateModules.init((App)this);
            var _modules_ = createModules(moduleClasses());
            this.Zezex_Linkd = (Zezex.Linkd.ModuleLinkd)_modules_[0];
        } catch (Throwable e) {
            this.Zeze.closeUninitialized(e);
            throw e;
        }
    }

    protected static App assemble(App app) throws Exception {
        app.initializeModules(app.Zezex_Linkd);
        return app;
    }

    @Override
    public final Zeze.Application getZeze() {
        return Zeze;
    }

    public static Class<?>[] moduleClasses() {
        return new Class<?>[] {
            Zezex.Linkd.ModuleLinkd.class,
        };
    }

    protected final void startModules() throws Exception {
        var app = (App)this;
        startComponent(() -> Zezex_Linkd.Start(app), () -> Zezex_Linkd.Stop(app));
    }

    @Override
    public void startLastModules() throws Exception {
        lock();
        try {
            Zezex_Linkd.StartLast();
        } finally {
            unlock();
        }
    }

    public final void stopBeforeModules() throws Exception {
        runBeforeStop(
                Zezex_Linkd::StopBefore);
    }

    protected final void startService() throws Exception {
        startComponent(LinkdService::start, LinkdService::stop);
        startComponent(ProviderService::start, ProviderService::stop);
    }
}
