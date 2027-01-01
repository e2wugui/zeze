"""Run with python Gen/tests/test_dynamic.py after publishing Gen."""
import os
import subprocess
import tempfile
import unittest
from pathlib import Path


GEN = Path(__file__).resolve().parents[2] / "publish" / "Gen.exe"


def project(name, bean, common="shared"):
    return (f'<project name="{name}" GenDir="{name}" CommonDir="{common}" '
            f'SrcDir="src{name}" platform="java"><bean ref="check.Demo.{bean}"/></project>')


class DynamicTest(unittest.TestCase):
    def generate(self, body, projects, error=None, *, solution="check", extra=""):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        (root / "test.xml").write_text(
            f'<solution name="{solution}" ModuleIdAllowRanges="101-102"><module name="Demo" id="101">'
            f'{body}</module>{extra}{projects}</solution>', encoding="utf-8")
        result = subprocess.run([GEN, "test.xml"], cwd=root, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=30)
        log = result.stdout.decode(errors="replace")
        if error:
            self.assertNotEqual(result.returncode, 0, log)
            self.assertIn(error, log)
        else:
            self.assertEqual(result.returncode, 0, log)
        return root

    model = """
        <bean name="Value"/>
        <dynamic name="Payload"><value bean="Value:7"/></dynamic>
        <bean name="Plain"><variable id="1" name="Item" type="Payload"/></bean>
        <bean name="Record" UseData="only"><variable id="1" name="Items" type="list[Payload]"/></bean>
    """

    def test_shared_output(self):
        for first, second in (("Plain", "Record"), ("Record", "Plain")):
            with self.subTest(first=first):
                root = self.generate(self.model, project("A", first) + project("B", second))
                code = (root / "shared/check/Demo/Payload.java").read_text(encoding="utf-8")
                self.assertIn("class Payload extends Zeze.Transaction.DynamicBean", code)
                self.assertIn("class Data extends Zeze.Transaction.DynamicData", code)
                self.assertIn("public Payload toBean()", code)

    def test_separate_outputs(self):
        root = self.generate(self.model, project("A", "Plain") + project("B", "Record", "other"))
        self.assertNotIn("class Data ", (root / "shared/check/Demo/Payload.java").read_text())
        self.assertNotIn("extends Zeze.Transaction.DynamicBean", (root / "other/check/Demo/Payload.java").read_text())

    @unittest.skipUnless(os.name == "nt", "Windows path comparison")
    def test_shared_output_case_and_cleanup(self):
        # Both directories are also scanned for obsolete files after generation.
        projects = project("A", "Plain", "shared").replace('GenDir="A"', 'GenDir="Shared"')
        projects += project("B", "Record", "Shared").replace('GenDir="B"', 'GenDir="shared"')
        root = self.generate(self.model, projects)
        package = root / "shared/check/Demo"
        code = (package / "Payload.java").read_text(encoding="utf-8")
        self.assertIn("class Payload extends Zeze.Transaction.DynamicBean", code)
        self.assertIn("class Data extends Zeze.Transaction.DynamicData", code)
        for name in ("Plain.java", "Record.java", "package-info.java"):
            self.assertTrue((package / name).is_file(), name)

    def test_readonly_output_collision(self):
        model = self.model.replace("Payload", "ValueReadOnly")
        self.generate(model, project("A", "Plain"), "ValueReadOnly.java")

    def test_builtin_reference(self):
        builtin = ('<module name="Builtin" id="102"><bean name="Value"/>'
                   '<dynamic name="Payload"><value bean="Value:7"/></dynamic></module>')
        body = '<bean name="Plain"><variable id="1" name="Item" type="Zeze.Builtin.Payload"/></bean>'
        client = project("A", "Plain").replace("check.Demo", "Zeze.Demo")
        for skip in (False, True):
            with self.subTest(skip=skip):
                config = client.replace("<project ", '<project BuiltinNG="true" ') if skip else client
                root = self.generate(body, config, solution="Zeze", extra=builtin)
                self.assertTrue((root / "shared/Zeze/Demo/Plain.java").exists())
                for name in ("Payload", "Value"):
                    self.assertEqual((root / f"shared/Zeze/Builtin/{name}.java").exists(), not skip)

    def test_constant_collision(self):
        extra = '<module name="Demo_A" id="102"><bean name="Value"/></module>'
        model = self.model.replace("Value", "A_Value").replace(
            "</dynamic>", '<value bean="check.Demo_A.Value:8"/></dynamic>')
        self.generate(model, project("A", "Plain"),
                      "TYPEID_check_Demo_A_Value: check.Demo.A_Value and check.Demo_A.Value", extra=extra)

    def test_java_type_names(self):
        for name in ("123Foo", "class", "true", "record", "var"):
            with self.subTest(name=name):
                self.generate(self.model.replace("Record", "Other").replace("Payload", name), project("A", "Plain"),
                              f"Java dynamic type name: check.Demo.{name}")
        self.generate(self.model.replace("Payload", "类型2"), project("A", "Plain"))

    def test_validate_before_writing_projects(self):
        model = self.model.replace('<value bean="Value:7"/>', '')
        root = self.generate(model, project("A", "Plain") + project("B", "Record"),
                             "Empty dynamic check.Demo.Payload")
        self.assertEqual(list(root.rglob("*.java")), [])

    def test_builtin_names(self):
        for name in ("long", "list", "vector2", "dynamic"):
            with self.subTest(name=name):
                self.generate(self.model.replace("Payload", name), project("A", "Plain"),
                              f"Reserved dynamic type name: check.Demo.{name}")

    def test_factory_declarations(self):
        for tag in ("CreateBeanFromSpecialTypeId", "CreateDataFromSpecialTypeId", "GetSpecialTypeIdFromBean"):
            for values in (("Foo::create", "Bar::create"), ("  ",)):
                with self.subTest(tag=tag, values=values):
                    nodes = "".join(f'<{tag} value="{value}"/>' for value in values)
                    model = self.model.replace("</dynamic>", nodes + "</dynamic>")
                    self.generate(model, project("A", "Plain"), f"Unexpected <{tag}> in check.Demo.Payload")

    def test_solution_prefix(self):
        client = project("A", "Plain").replace("<project ", '<project SolutionName="Client" ')
        root = self.generate(self.model, client + project("B", "Record"))
        code = (root / "shared/Clientcheck/Demo/Payload.java").read_text(encoding="utf-8")
        self.assertIn("package Clientcheck.Demo;", code)
        self.assertIn('"Clientcheck.Demo.Payload"', code)
        self.assertIn("protected Zeze.Metadata.Schema.DynamicDef schema()", code)
        self.assertIn("return SCHEMA;", code)
        self.assertNotIn("REGISTRY", code)
        self.assertNotIn("class Data ", code)

    def test_only_data_candidate(self):
        model = self.model.replace('name="Value"', 'name="Value" UseData="only"')
        self.generate(model, project("A", "Plain"), "check.Demo.Value is Data-only")
        self.generate(model, project("B", "Record"))
        custom = model.replace("</dynamic>", '<CreateBeanFromSpecialTypeId value="Factory::create"/></dynamic>')
        self.generate(custom, project("A", "Plain"), "Unexpected <CreateBeanFromSpecialTypeId>")

    def test_removed_preserve_unknown(self):
        for value in ("true", "false"):
            self.generate(self.model.replace('name="Payload"', f'name="Payload" preserveUnknown="{value}"'),
                          project("A", "Plain"), "Remove preserveUnknown")

    def test_removed_base(self):
        for platform in ("java", "conf+cs+net"):
            for tag, name in (("bean", "Plain"), ("dynamic", "Payload")):
                with self.subTest(platform=platform, tag=tag):
                    model = self.model.replace(f'name="{name}"', f'name="{name}" base="Value"')
                    self.generate(model, project("A", "Plain").replace('platform="java"', f'platform="{platform}"'),
                                  f"{tag}.base is no longer supported at check.Demo.{name}")

    def test_extensible_does_not_publish_partial_accessors(self):
        model = self.model.replace('name="Payload"', 'name="Payload" extensible="true"').replace('Value:7', 'Value')
        for extensible, body in ((True, model), (False, self.model)):
            root = self.generate(body.replace('name="Plain"', 'name="Plain" UseData="true"'), project("A", "Plain"))
            files = root / "shared/check/Demo"
            for name, method in (("Plain", "getItem_check_Demo_Value()"),
                                 ("Plain", "setItem(check.Demo.Value "),
                                 ("Plain", "setItem(check.Demo.Value.Data "),
                                 ("PlainReadOnly", "getItem_check_Demo_ValueReadOnly()"),
                                 ("Payload", "TYPEID_check_Demo_Value")):
                self.assertEqual(method in (files / (name + ".java")).read_text(), not extensible, method)
            code = (files / "Plain.java").read_text()
            self.assertIn("getItem()", code)
            self.assertIn("getItemReadOnly()", code)

    def test_java_module_start_order(self):
        modules = '<module ref="Demo"/><module ref="Activity"/>'
        for first in ("Demo", "Activity"):
            order = f'<ModuleStartOrder><start module="{first}"/></ModuleStartOrder>'
            spec = project("A", "Plain").replace("</project>", modules + order + "</project>")
            root = self.generate(self.model, spec, extra='<module name="Activity" id="102"/>')
            code = (root / "A/check/AbstractApp.java").read_text()
            self.assertNotIn("void startModules(", code)
            self.assertNotIn("void wireModules(", code)
            for path in ("A/check/Demo/AbstractModule.java", "srcA/check/Demo/ModuleDemo.java"):
                module = (root / path).read_text()
                self.assertNotIn("void Start(", module)
                self.assertNotIn("void Stop(", module)
            self.assertNotIn("setModuleStartOrder(", code)
            second = "Activity" if first == "Demo" else "Demo"
            self.assertLess(code.index(f"check.{first}.Module{first}.class"),
                            code.index(f"check.{second}.Module{second}.class"))
            for index, name in enumerate((first, second)):
                self.assertIn(f"this.check_{name} = (check.{name}.Module{name})_modules_[{index}];", code)
            self.assertNotIn("Singleton", (root / "srcA/check/App.java").read_text())

    def test_project_extensions_are_isolated(self):
        model = self.model.replace('name="Payload"', 'name="Payload" extensible="true"').replace('Value:7', 'Value')
        extra = ('<module name="Activity" id="102"><bean name="TimerData"/>'
                 '<extend ref="check.Demo.Payload"><value bean="TimerData"/></extend></module>')
        first = project("A", "Plain").replace("</project>", '<module ref="Activity"/></project>')
        root = self.generate(model, first + project("B", "Record"), extra=extra)
        self.assertNotIn("TimerData", (root / "shared/check/Demo/Payload.java").read_text())
        self.assertFalse((root / "A/check/Schemas.java").exists())
        self.assertFalse((root / "B/check/Schemas.java").exists())
        module = (root / "A/check/Activity/AbstractModule.java").read_text()
        self.assertIn(".extend(check.Demo.Payload.SCHEMA, check.Activity.TimerData.SCHEMA)", module)
        self.assertNotIn("registerExtensions(", module)
        app_code = (root / "A/check/AbstractApp.java").read_text()
        self.assertIn("public static Class<?>[] moduleClasses()", app_code)
        self.assertIn("createModules(moduleClasses())", app_code)
        bean_code = (root / "shared/check/Activity/TimerData.java").read_text()
        self.assertIn("TimerData::new", bean_code)
        self.assertIn("Data::new", bean_code)

    def test_component_schema_survives_last_extension_and_cross_module_reference(self):
        framework = GEN.parents[1] / "ZezeJava/ZezeJava/solution.zeze.xml"
        extra = f"""
            <import file="{framework.as_posix()}"/>
            <module name="Store" id="102">
                <bean name="Record">
                    <variable id="1" name="Items" type="list[Zeze.Builtin.Timer.TimerCustomData]"/>
                </bean>
                <table name="tRecords" key="long" value="Record"/>
                <table name="tIgnored" key="long" value="Record" noSchema="true"/>
                <table name="tLocal" key="long" value="Record" memory="true"/>
            </module>"""
        projects = """
            <component name="Store" GenDir="component" SrcDir="src" PackagePath="check/Store" platform="zeze+java">
                <service name="" handle="server"><module ref="Store"/></service>
            </component>
            <project name="App" GenDir="out" SrcDir="src" platform="java"><module ref="Demo"/></project>"""
        payload = """
            <bean name="Detail"><variable id="1" name="Count" type="long"/></bean>
            <bean name="Payload"><variable id="1" name="Info" type="Detail"/></bean>"""
        extension = '<extend ref="Zeze.Builtin.Timer.TimerCustomData"><value bean="Payload"/></extend>'
        old = self.generate(payload + extension, projects, extra=extra)
        new = self.generate(payload, projects, extra=extra)
        record_path = "component/check/Store/Record.java"
        base = (old / record_path).read_text()
        self.assertEqual(base, (new / record_path).read_text())
        self.assertIn("Zeze.Builtin.Timer.TimerCustomData.class", base)
        self.assertNotIn("check.Demo.Payload", base)
        table = (old / "component/check/Store/tRecords.java").read_text()
        self.assertIn("public static final Zeze.Metadata.Schema.TableDef SCHEMA", table)
        self.assertNotIn("getSchema()", table)
        self.assertNotIn("TableDef schema()", table)
        for name in ("tIgnored", "tLocal"):
            self.assertNotIn("TableDef SCHEMA", (old / f"component/check/Store/{name}.java").read_text())
        component = (old / "src/check/Store/AbstractStore.java").read_text()
        self.assertIn("Zeze.Metadata.Schema.ModuleDef SCHEMA = Zeze.Metadata.Schema.module().build();", component)
        self.assertNotIn(".table(", component)
        extended = self.generate(payload, projects, extra=extra.replace(
            '<bean name="Record">', '<extend ref="Zeze.Builtin.Timer.TimerCustomData">'
            '<value bean="Record"/></extend><bean name="Record">'))
        component = (extended / "src/check/Store/AbstractStore.java").read_text()
        self.assertIn(".extend(Zeze.Builtin.Timer.TimerCustomData.SCHEMA, check.Store.Record.SCHEMA)", component)
        self.assertNotIn("registerExtensions(", component)
        self.assertFalse((old / "out/check/Schemas.java").exists())
        self.assertFalse((new / "out/check/Schemas.java").exists())
        module_before = (old / "out/check/Demo/AbstractModule.java").read_text()
        module_after = (new / "out/check/Demo/AbstractModule.java").read_text()
        self.assertIn(".extend(Zeze.Builtin.Timer.TimerCustomData.SCHEMA, check.Demo.Payload.SCHEMA)", module_before)
        self.assertNotIn("registerExtensions(", module_before)
        self.assertIn("Detail.class", (old / "out/check/Demo/Payload.java").read_text())
        self.assertNotIn("registerExtensions(", module_after)

    def test_reject_invalid_extensions(self):
        ref = '<extend ref="Payload"><value bean="Value"/></extend>'
        self.generate(self.model + ref, project("A", "Plain"), "Cannot extend closed dynamic")
        model = self.model.replace('name="Payload"', 'name="Payload" extensible="true"')
        self.generate(model, project("A", "Plain"), "requires natural Bean type IDs")
        model = model.replace('Value:7', 'Value')
        app = project("A", "Plain").replace("</project>", '<module ref="Demo"/></project>')
        self.generate(model + ref, app, "Duplicate candidate or typeId")
        self.generate(model + '<extend ref="Payload"/>', app, "Empty extension")
        self.generate(model + '<extend ref="Missing"/>', app, "NamedObject not found")
        self.generate(model, app, "<extend> must be declared inside a <module>",
                      extra='<extend ref="check.Demo.Payload"><value bean="check.Demo.Value"/></extend>')

    def test_nullable_name(self):
        model = self.model.replace("Payload", "Nullable")
        self.generate(model, project("A", "Plain"), "Reserved Java dynamic type name: check.Demo.Nullable")
        self.generate(model, project("B", "Record"), "Reserved Java dynamic type name: check.Demo.Nullable")
        self.generate(model, project("C", "Plain").replace('platform="java"', 'platform="conf+cs+net"'))

    def test_data_name(self):
        model = self.model.replace("Payload", "Data")
        self.generate(model, project("A", "Record"), "check.Demo.Data conflicts")
        self.generate(model, project("A", "Plain"))

    def test_duplicate_candidate(self):
        model = self.model.replace("</dynamic>", '<value bean="check.Demo.Value:8"/></dynamic>')
        self.generate(model, project("A", "Plain"), "Duplicate dynamic bean or id")

    def test_mapping_cycle(self):
        self.generate("""
            <dynamic name="Link"><value bean="Node"/></dynamic>
            <bean name="Node" MappingClass="true"><variable id="1" name="Next" type="Link"/></bean>
        """, """<project name="A" GenDir="out" SrcDir="src" platform="java" MappingClass="true">
            <module ref="check.Demo"/></project>""", "MappingClass cycle at check.Demo.Node")


if __name__ == "__main__":
    unittest.main()
