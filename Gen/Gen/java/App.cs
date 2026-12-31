using System;
using System.Collections.Generic;
using System.IO;
using Zeze.Util;

namespace Zeze.Gen.java
{
    public class App
    {
        readonly Project project;
        readonly string genDir;
        readonly string srcDir;

        public App(Project project, string genDir, string srcDir)
        {
            this.project = project;
            this.genDir = genDir;
            this.srcDir = srcDir;
        }

        public void Make()
        {
            MakeAbstractApp();
            MakeStarterApp();
        }

        void MakeAbstractApp()
        {
            JSpecify.GenPackageInfo(project.Solution, genDir);
            using StreamWriter sw = project.Solution.OpenWriter(genDir, "AbstractApp.java");
            if (sw == null)
                return;

            var orderedStartModules = new List<Module>(project.AllOrderDefineModules.Count);
            var seen = new HashSet<Module>();
            foreach (var m in project.ModuleStartOrder)
            {
                if (!seen.Add(m))
                    throw new InvalidOperationException($"Duplicate ModuleStartOrder: {m.Path(".")}");
                orderedStartModules.Add(m);
            }
            foreach (Module m in project.AllOrderDefineModules)
            {
                if (seen.Add(m))
                    orderedStartModules.Add(m);
            }

            sw.WriteLine("// auto-generated @formatter:off");
            sw.WriteLine("package " + project.Solution.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import org.jspecify.annotations.Nullable;");
            sw.WriteLine();
            sw.WriteLine("public abstract class AbstractApp extends Zeze.AppBase {");
            // Final non-null fields
            sw.WriteLine("    public final Zeze.Application Zeze;");
            if (project.Services.Count > 0)
            {
                sw.WriteLine();
                foreach (Service m in project.Services.Values)
                    sw.WriteLine($"    public final {m.FullName} {m.Name};");
            }
            if (project.AllOrderDefineModules.Count > 0)
            {
                sw.WriteLine();
                foreach (Module m in project.AllOrderDefineModules)
                {
                    string moduleName = Program.Upper1(m.Name);
                    var fullname = m.Path("_");
                    sw.WriteLine($"    public final {m.Path(".", $"Module{moduleName}")} {fullname};");
                }
            }
            sw.WriteLine();

            // Constructors
            sw.WriteLine("    protected AbstractApp(Zeze.@Nullable Config config) throws Exception {");
            sw.WriteLine($"        this.Zeze = new Zeze.Application(\"{project.Name}\", config);");
            foreach (Service m in project.Services.Values)
                sw.WriteLine($"        this.{m.Name} = new {m.FullName}(this.Zeze);");
            if (project.AllOrderDefineModules.Count > 0)
            {
                sw.WriteLine("        var _modules_ = createModules(moduleClasses());");
                int index = 0;
                foreach (Module m in project.AllOrderDefineModules)
                {
                    string className = m.Path(".", "Module" + Program.Upper1(m.Name));
                    var fullname = m.Path("_");
                    sw.WriteLine($"        this.{fullname} = ({className})_modules_[{index}];");
                    index++;
                }
            }
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    protected final void initializeModules() throws Exception {");
            sw.WriteLine("        Zeze.initialize(this);");
            var names = new List<string>();
            foreach (Module m in project.AllOrderDefineModules)
                names.Add(m.Path("_"));
            sw.WriteLine($"        super.initializeModules({string.Join(", ", names)});");
            sw.WriteLine("    }");
            sw.WriteLine();

            var hasServlet = false;
            foreach (Module m in project.AllOrderDefineModules)
                hasServlet |= ModuleFormatter.HasServlet(m);

            sw.WriteLine("    @Override");
            sw.WriteLine("    public final Zeze.Application getZeze() {");
            sw.WriteLine("        return Zeze;");
            sw.WriteLine("    }");
            sw.WriteLine();
            if (hasServlet)
            {
                sw.WriteLine("    public abstract Zeze.Netty.HttpServer getHttpServer();");
                sw.WriteLine();
            }

            sw.WriteLine("    public static Class<?>[] moduleClasses() {");
            sw.WriteLine("        return new Class<?>[] {");
            foreach (Module m in project.AllOrderDefineModules)
                sw.WriteLine($"            {m.Path(".", "Module" + Program.Upper1(m.Name))}.class,");
            sw.WriteLine("        };");
            sw.WriteLine("    }");
            sw.WriteLine();

            sw.WriteLine("    protected final void startModules() throws Exception {");
            if (orderedStartModules.Count > 0)
                sw.WriteLine("        var app = (App)this;");
            foreach (var m in orderedStartModules)
            {
                var name = m.Path("_");
                sw.WriteLine($"        startComponent(() -> {name}.Start(app), () -> {name}.Stop(app));");
            }
            sw.WriteLine("    }");
            sw.WriteLine();

            // startLastModules
            sw.WriteLine("    protected final void startLastModules() throws Exception {");
            if (orderedStartModules.Count > 0)
            {
                sw.WriteLine("        lock();");
                sw.WriteLine("        try {");
                foreach (var m in orderedStartModules)
                    sw.WriteLine($"            {m.Path("_")}.StartLast();");
                sw.WriteLine("        } finally {");
                sw.WriteLine("            unlock();");
                sw.WriteLine("        }");
            }
            sw.WriteLine("    }");
            sw.WriteLine();

            sw.WriteLine("    public final void stopBeforeModules() throws Exception {");
            if (orderedStartModules.Count > 0)
            {
                sw.WriteLine("        runBeforeStop(");
                for (int i = orderedStartModules.Count - 1; i >= 0; --i)
                {
                    var end = i == 0 ? ");" : ",";
                    sw.WriteLine($"                {orderedStartModules[i].Path("_")}::StopBefore{end}");
                }
            }
            sw.WriteLine("    }");
            sw.WriteLine();

            sw.WriteLine("    protected final void startService() throws Exception {");
            foreach (Service m in project.Services.Values)
                sw.WriteLine($"        startComponent({m.Name}::start, {m.Name}::stop);");
            sw.WriteLine("    }");
            sw.WriteLine("}");
        }

        void MakeStarterApp()
        {
            string fullDir = project.Solution.GetFullPath(srcDir);
            string fullFileName = Path.Combine(fullDir, "App.java");
            if (File.Exists(fullFileName))
                return;

            FileSystem.CreateDirectory(fullDir);
            using StreamWriter sw = Program.OpenStreamWriter(fullFileName);
            if (sw == null)
                return;

            sw.WriteLine("package " + project.Solution.Path() + ";");
            sw.WriteLine();
            sw.WriteLine("import Zeze.Config;");
            var http = false;
            foreach (Module m in project.AllOrderDefineModules)
                http |= ModuleFormatter.HasServlet(m);
            sw.WriteLine();
            sw.WriteLine("public class App extends AbstractApp {");
            sw.WriteLine("    private static final Singleton<App> singleton = new Singleton<>();");
            sw.WriteLine();
            sw.WriteLine("    public static App getInstance() {");
            sw.WriteLine("        return singleton.get();");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    public static App startInstance() throws Exception {");
            sw.WriteLine("        return singleton.start(() -> create(Config.load(\"zeze.xml\")), App::start);");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    public static App startInstance(Config config) throws Exception {");
            sw.WriteLine("        return singleton.startFresh(() -> create(config), App::start);");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    public static void stopInstance() throws Exception {");
            sw.WriteLine("        singleton.stop();");
            sw.WriteLine("    }");
            sw.WriteLine();
            sw.WriteLine("    public static App create(Config config) throws Exception {");
            sw.WriteLine("        var app = new App(config);");
            sw.WriteLine("        app.initializeModules();");
            sw.WriteLine("        return app;");
            sw.WriteLine("    }");
            sw.WriteLine();
            if (http)
            {
                sw.WriteLine("    private final Zeze.Netty.HttpServer httpServer;");
                sw.WriteLine();
                sw.WriteLine("    @Override");
                sw.WriteLine("    public Zeze.Netty.HttpServer getHttpServer() {");
                sw.WriteLine("        return httpServer;");
                sw.WriteLine("    }");
                sw.WriteLine();
                sw.WriteLine("    private App(Config config) throws Exception {");
                sw.WriteLine("        super(config);");
                sw.WriteLine("        this.httpServer = new Zeze.Netty.HttpServer(Zeze);");
                sw.WriteLine("    }");
            }
            else
            {
                sw.WriteLine("    private App(Config config) throws Exception {");
                sw.WriteLine("        super(config);");
                sw.WriteLine("    }");
            }
            sw.WriteLine();
            sw.WriteLine("    @Override");
            sw.WriteLine("    protected void onStart() throws Exception {");
            sw.WriteLine("        startModules();");
            if (http)
                sw.WriteLine("        startComponent(() -> httpServer.start(\"127.0.0.1\", Integer.getInteger(\"zeze.http.port\", 0)).sync(), httpServer::close);");
            sw.WriteLine("        startService();");
            sw.WriteLine("    }");
            sw.WriteLine("}");
        }
    }
}
