// auto-generated @formatter:off
package Zezex;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
    public final Zeze.Application Zeze;

    public final Zezex.LinkdService LinkdService;
    public final Zezex.ProviderService ProviderService;

    public final Zezex.Linkd.ModuleLinkd Zezex_Linkd;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this.Zeze = new Zeze.Application("linkd", config);
        this.LinkdService = new Zezex.LinkdService(this.Zeze);
        this.ProviderService = new Zezex.ProviderService(this.Zeze);
        var _modules_ = createModules(moduleClasses());
        this.Zezex_Linkd = (Zezex.Linkd.ModuleLinkd)_modules_[0];
    }

    protected final void initializeModules() throws Exception {
        Zeze.initialize(this);
        super.initializeModules(Zezex_Linkd);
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

    protected final void startLastModules() throws Exception {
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
