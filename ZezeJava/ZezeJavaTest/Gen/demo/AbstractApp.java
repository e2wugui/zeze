// auto-generated @formatter:off
package demo;

import org.jspecify.annotations.Nullable;

public abstract class AbstractApp extends Zeze.AppBase {
    public final Zeze.Application Zeze;

    public final demo.TestServer TestServer;

    public final demo.Game.ModuleGame demo_Game;
    public final demo.web.ModuleWeb demo_web;
    public final demo.Module1.ModuleModule1 demo_Module1;
    public final demo.Module1.Module11.ModuleModule11 demo_Module1_Module11;
    public final demo.M6.ModuleM6 demo_M6;
    public final demo.M6.M7.ModuleM7 demo_M6_M7;
    public final TaskTest.TaskExt.ModuleTaskExt TaskTest_TaskExt;
    public final demo.ModuleGTable.ModuleModuleGTable demo_ModuleGTable;

    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {
        this.Zeze = new Zeze.Application("ZezeJavaTest", config, this);
        this.TestServer = new demo.TestServer(this.Zeze);
        var _modules_ = createModules(moduleClasses());
        this.demo_Game = (demo.Game.ModuleGame)_modules_[0];
        this.demo_web = (demo.web.ModuleWeb)_modules_[1];
        this.demo_Module1 = (demo.Module1.ModuleModule1)_modules_[2];
        this.demo_Module1_Module11 = (demo.Module1.Module11.ModuleModule11)_modules_[3];
        this.demo_M6 = (demo.M6.ModuleM6)_modules_[4];
        this.demo_M6_M7 = (demo.M6.M7.ModuleM7)_modules_[5];
        this.TaskTest_TaskExt = (TaskTest.TaskExt.ModuleTaskExt)_modules_[6];
        this.demo_ModuleGTable = (demo.ModuleGTable.ModuleModuleGTable)_modules_[7];
    }

    @Override
    public final Zeze.Application getZeze() {
        return Zeze;
    }

    public abstract Zeze.Netty.HttpServer getHttpServer();

    public static Class<?>[] moduleClasses() {
        return new Class<?>[] {
            demo.Game.ModuleGame.class,
            demo.web.ModuleWeb.class,
            demo.Module1.ModuleModule1.class,
            demo.Module1.Module11.ModuleModule11.class,
            demo.M6.ModuleM6.class,
            demo.M6.M7.ModuleM7.class,
            TaskTest.TaskExt.ModuleTaskExt.class,
            demo.ModuleGTable.ModuleModuleGTable.class,
        };
    }

    protected final void startService() throws Exception {
        startComponent(TestServer::start, TestServer::stop);
    }
}
