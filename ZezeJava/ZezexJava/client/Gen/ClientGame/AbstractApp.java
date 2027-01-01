// auto-generated @formatter:off
package ClientGame;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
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
        this.Zeze = new Zeze.Application("client", config, this);
        this.ClientService = new ClientGame.ClientService(this.Zeze);
        var _modules_ = createModules(moduleClasses());
        this.Zeze_Builtin_Game_Online = (Zeze.Builtin.Game.Online.ModuleOnline)_modules_[0];
        this.Zeze_Builtin_Game_Bag = (Zeze.Builtin.Game.Bag.ModuleBag)_modules_[1];
        this.Zeze_Builtin_LinkdBase = (Zeze.Builtin.LinkdBase.ModuleLinkdBase)_modules_[2];
        this.ClientZezex_Linkd = (ClientZezex.Linkd.ModuleLinkd)_modules_[3];
        this.ClientGame_Login = (ClientGame.Login.ModuleLogin)_modules_[4];
        this.ClientGame_Fight = (ClientGame.Fight.ModuleFight)_modules_[5];
        this.ClientGame_Equip = (ClientGame.Equip.ModuleEquip)_modules_[6];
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

    protected final void startService() throws Exception {
        startComponent(ClientService::start, ClientService::stop);
    }
}
