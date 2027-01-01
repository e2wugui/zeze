// auto-generated @formatter:off
package Zezex;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
    public final Zeze.Application Zeze;

    public final Zezex.LinkdService LinkdService;
    public final Zezex.ProviderService ProviderService;

    public final Zezex.Linkd.ModuleLinkd Zezex_Linkd;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this.Zeze = new Zeze.Application("linkd", config, this);
        this.LinkdService = new Zezex.LinkdService(this.Zeze);
        this.ProviderService = new Zezex.ProviderService(this.Zeze);
        var _modules_ = createModules(moduleClasses());
        this.Zezex_Linkd = (Zezex.Linkd.ModuleLinkd)_modules_[0];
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

    protected final void startService() throws Exception {
        startComponent(LinkdService::start, LinkdService::stop);
        startComponent(ProviderService::start, ProviderService::stop);
    }
}
