// auto-generated @formatter:off
package demo;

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
            rollbackUninitialized(core.Zeze, failure);
            throw failure;
        }
    }

    public static final class Core {
        public final Zeze.Application Zeze;
        public final demo.TestServer TestServer;

        public Core() throws Exception {
            this(null);
        }

        public Core(Zeze.@Nullable Config config) throws Exception {
            this.Zeze = new Zeze.Application("ZezeJavaTest", config);
            try {
                this.TestServer = new demo.TestServer(this.Zeze);
            } catch (Throwable e) {
                this.Zeze.closeUninitialized(e);
                throw e;
            }
        }
    }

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
        this(new Core(config));
    }

    protected AbstractApp(Core core) throws Exception {
        this.Zeze = core.Zeze;
        this.TestServer = core.TestServer;
        try {
            this.Zeze.initialize(this);
            var _modules_ = createModules(moduleClasses());
            this.demo_Game = (demo.Game.ModuleGame)_modules_[0];
            this.demo_web = (demo.web.ModuleWeb)_modules_[1];
            this.demo_Module1 = (demo.Module1.ModuleModule1)_modules_[2];
            this.demo_Module1_Module11 = (demo.Module1.Module11.ModuleModule11)_modules_[3];
            this.demo_M6 = (demo.M6.ModuleM6)_modules_[4];
            this.demo_M6_M7 = (demo.M6.M7.ModuleM7)_modules_[5];
            this.TaskTest_TaskExt = (TaskTest.TaskExt.ModuleTaskExt)_modules_[6];
            this.demo_ModuleGTable = (demo.ModuleGTable.ModuleModuleGTable)_modules_[7];
        } catch (Throwable e) {
            rollbackUninitialized(e);
            throw e;
        }
    }

    protected static App assemble(App app) throws Exception {
        app.initializeModules(app.demo_Game, app.demo_web, app.demo_Module1, app.demo_Module1_Module11, app.demo_M6, app.demo_M6_M7, app.TaskTest_TaskExt, app.demo_ModuleGTable);
        return app;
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

    protected final void startModules() throws Exception {
        var app = (App)this;
        startComponent(() -> demo_Game.Start(app), () -> demo_Game.Stop(app));
        startComponent(() -> demo_web.Start(app), () -> demo_web.Stop(app));
        startComponent(() -> demo_Module1.Start(app), () -> demo_Module1.Stop(app));
        startComponent(() -> demo_Module1_Module11.Start(app), () -> demo_Module1_Module11.Stop(app));
        startComponent(() -> demo_M6.Start(app), () -> demo_M6.Stop(app));
        startComponent(() -> demo_M6_M7.Start(app), () -> demo_M6_M7.Stop(app));
        startComponent(() -> TaskTest_TaskExt.Start(app), () -> TaskTest_TaskExt.Stop(app));
        startComponent(() -> demo_ModuleGTable.Start(app), () -> demo_ModuleGTable.Stop(app));
    }

    protected final void startLastModules() throws Exception {
        lock();
        try {
            demo_Game.StartLast();
            demo_web.StartLast();
            demo_Module1.StartLast();
            demo_Module1_Module11.StartLast();
            demo_M6.StartLast();
            demo_M6_M7.StartLast();
            TaskTest_TaskExt.StartLast();
            demo_ModuleGTable.StartLast();
        } finally {
            unlock();
        }
    }

    public final void stopBeforeModules() throws Exception {
        runBeforeStop(
                demo_ModuleGTable::StopBefore,
                TaskTest_TaskExt::StopBefore,
                demo_M6_M7::StopBefore,
                demo_M6::StopBefore,
                demo_Module1_Module11::StopBefore,
                demo_Module1::StopBefore,
                demo_web::StopBefore,
                demo_Game::StopBefore);
    }

    protected final void startService() throws Exception {
        startComponent(TestServer::start, TestServer::stop);
    }
}
