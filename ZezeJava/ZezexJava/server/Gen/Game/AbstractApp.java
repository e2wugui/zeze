// auto-generated @formatter:off
package Game;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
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
        this.Zeze = new Zeze.Application("server", config, this);
        this.Server = new Game.Server(this.Zeze);
        this.ServerDirect = new Game.ServerDirect(this.Zeze);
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

    protected final void startService() throws Exception {
        startComponent(Server::start, Server::stop);
        startComponent(ServerDirect::start, ServerDirect::stop);
    }
}
