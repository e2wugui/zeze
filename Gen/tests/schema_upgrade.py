"""JDK 21 end-to-end probe. Run after PublishGen and :ZezeJava:classes :ZezeJava:copyJar."""
import os
import re
import subprocess
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
ZEZE = ROOT / "ZezeJava/ZezeJava"
TEST = ROOT / "ZezeJava/ZezeJavaTest"
GEN = ROOT / "publish/Gen.exe"


def default_classpath():
    classes = ZEZE / "build/classes/java/main"
    resources = ZEZE / "build/resources/main"
    jars = sorted((ZEZE / "lib").glob("*.jar"))
    if not classes.is_dir() or not jars:
        raise RuntimeError(
            "Missing ZezeJava classes or lib jars; run "
            "'gradlew.bat :ZezeJava:classes :ZezeJava:copyJar' in ZezeJava first "
            "or set ZEZE_TEST_CLASSPATH."
        )
    entries = [classes]
    if resources.is_dir():
        entries.append(resources)
    entries.extend(jars)
    return os.pathsep.join(str(p) for p in entries)


CP = (os.environ.get("ZEZE_TEST_CLASSPATH") or default_classpath()).replace("\\", "/")


def compile_java(root, out, *sources):
    args = root / "compile.args"
    args.write_text(f'-proc:none -encoding UTF-8 -classpath "{CP}" -d {out}\n'
                    + "\n".join(str(p.relative_to(root).as_posix()) for p in sources), encoding="utf8")
    subprocess.run(["javac", "@compile.args"], check=True, cwd=root)


def run(root):
    xml = (TEST / "solution.xml").read_text(encoding="utf8")
    xml = xml[:xml.index('<project name="CxxTest"')] + "</solution>"
    xml = re.sub(r'<import file="([^"]+)"', lambda m: f'<import file="{(TEST / m[1]).resolve().as_posix()}"', xml)
    removal = r'<extend ref="Zeze.Builtin.Timer.TimerCustomData">.*?</extend>'
    v2, count = re.subn(removal, "", xml, flags=re.S)
    assert count == 1
    # Add a second extension with a nested bean, then independently break that bean
    # and remove just one of the two extensions.
    nested = '<variable id="1" name="DetailCount" type="long"/>'
    expanded = xml.replace('<bean name="BTimerPayload">', f"""
        <bean name="PayloadDetail">{nested}</bean>
        <bean name="SecondPayload"><variable id="1" name="Detail" type="PayloadDetail"/></bean>
        <bean name="BTimerPayload">""").replace('<value bean="BTimerPayload"/>',
                                              '<value bean="BTimerPayload"/><value bean="SecondPayload"/>')
    broken = expanded.replace(nested, nested.replace('long', 'string'))
    partial = expanded.replace('<value bean="BTimerPayload"/>', '')
    for version, text in (("before", xml), ("after", v2), ("expanded", expanded),
                          ("broken", broken), ("partial", partial)):
        path = root / version
        path.mkdir()
        (path / "solution.xml").write_text(text, encoding="utf8")
        subprocess.run([GEN, "solution.xml"], check=True, cwd=path, stdout=subprocess.DEVNULL)
        demo = path / "Gen/demo"
        # Compile the generated module declaration in the same isolated loader as its candidates.
        stub = path / "App.java"
        stub.write_text("package demo; public class App { public Zeze.Application Zeze; }", encoding="utf8")
        assert not (demo / "Schemas.java").exists()
        compile_java(root, version, stub, *(demo / "Game").glob("*.java"))
    assert (root / "before/Gen/demo/Game/BTimerPayload.java").read_bytes() == (root / "after/Gen/demo/Game/BTimerPayload.java").read_bytes()

    # A second root lives in an independently compiled component. Neither project names its table.
    (root / "store.xml").write_text(f"""<solution name="store" ModuleIdAllowRanges="101">
        <import file="{(ROOT / 'ZezeJava/ZezeJava/solution.zeze.xml').as_posix()}"/>
        <module name="Store" id="101">
            <bean name="Row">
                <variable id="1" name="Items" type="list[Zeze.Builtin.Timer.TimerCustomData]"/>
                <variable id="2" name="Extra" type="Zeze.Builtin.Timer.TimerCustomData"/>
            </bean>
            <table name="tRows" key="long" value="Row"/>
        </module>
        <component name="Store" GenDir="component" SrcDir="src" PackagePath="store/Store" platform="zeze+java" BuiltinNG="true">
            <service name="" handle="server"><module ref="Store"/></service>
        </component>
    </solution>""", encoding="utf8")
    subprocess.run([GEN, "store.xml"], check=True, cwd=root, stdout=subprocess.DEVNULL)
    (root / "Upgrade.java").write_text(PROBE, encoding="utf8")
    compile_java(root, "probe", root / "Upgrade.java", *(root / "component/store/Store").glob("*.java"))
    # Each release has its own static factories. Carry the actual V4 bytes across restarts.
    for version in ("before", "after", "expanded", "expanded", "broken", "partial"):
        (root / "run.args").write_text(f'-ea -cp "probe{os.pathsep}{version}{os.pathsep}{CP}" Upgrade {version}', encoding="utf8")
        subprocess.run(["java", "@run.args"], cwd=root, check=True, timeout=90)


PROBE = """
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import Zeze.Application;
import Zeze.Config;
import Zeze.Metadata.Schema;
import Zeze.Serialize.ByteBuffer;

public class Upgrade {
    static ByteBuffer key(Application app) {
        var key = ByteBuffer.Allocate();
        key.WriteString("zeze.Schemas.V4." + app.getConfig().getServerId());
        return key;
    }

    static byte[] snapshot(Application app) {
        return app.getDatabase("").requireDirectOperates().getDataWithVersion(key(app)).data.Copy();
    }

    static void run(boolean timer, String version) throws Exception {
        var file = Path.of("schema-" + timer + ".v4");
        byte[] stored = Files.exists(file) ? Files.readAllBytes(file) : null;
        boolean first = version.equals("before");
        boolean compatible = first || version.equals("expanded");
        boolean hasOriginal = !version.equals("after") && !version.equals("partial");
        boolean hasSecond = !first && !version.equals("after");
        var moduleSchema = (Schema.ModuleDef)Class.forName("demo.Game.AbstractModule").getField("SCHEMA").get(null);
        var conf = new Config();
        conf.setServiceManager("disable");
        conf.setServerId(timer ? 711 : 712);
        conf.setDefaultTableConf(new Config.TableConf());
        var db = new Config.DatabaseConf();
        db.setDatabaseUrl("schema-upgrade-" + timer);
        conf.getDatabaseConfMap().put("", db);
        var app = new Application("Upgrade", conf);
        if (stored != null)
            app.getDatabase("").requireDirectOperates().saveDataWithSameVersion(key(app), ByteBuffer.Wrap(stored), 0);
        if (!moduleSchema.extensions().isEmpty())
            app.registerExtensions(moduleSchema.extensions());
        Zeze.Transaction.Table table = timer ? new Zeze.Builtin.Timer.tNodes() : new store.Store.tRows();
        app.addTable("", table);
        try {
            try {
                app.start();
                assert compatible : "accepted incompatible " + version;
                Files.write(file, snapshot(app));
            } catch (IllegalStateException ex) {
                if (compatible || !ex.getMessage().contains("Found Incompatible"))
                    throw ex;
                assert Arrays.equals(stored, snapshot(app));
            }
            var schemas = app.getSchemaSnapshot();
            assert schemas.tables().containsKey(table.getName());
            assert !timer || schemas.beans().containsKey("Zeze.Builtin.Timer.BNode");
            var bean = schemas.beans().get(timer ? "Zeze.Builtin.Timer.BTimer" : "store.Store.Row");
            for (int id : timer ? new int[]{4} : new int[]{1, 2}) {
                var map = bean.fields().get(id).dynamicBeans();
                assert map.size() == 4 + (hasOriginal ? 1 : 0) + (hasSecond ? 1 : 0);
                assert hasSecond == schemas.beans().containsKey("demo.Game.PayloadDetail");
                assert hasOriginal == "demo.Game.BTimerPayload".equals(map.get(-657849324362804513L));
            }
        } finally {
            app.stop();
        }
    }

    public static void main(String[] args) throws Exception {
        run(true, args[0]);
        run(false, args[0]);
        System.out.println("Timer and cross-module upgrade checks passed");
    }
}
"""

if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as tmp:
        run(Path(tmp))
