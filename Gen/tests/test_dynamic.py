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
        model = self.model.replace('<value bean="Value:7"/>',
                                   '<GetSpecialTypeIdFromBean value="Factory::id"/>'
                                   '<CreateBeanFromSpecialTypeId value="Factory::create"/>')
        root = self.generate(model, project("A", "Plain") + project("B", "Record"),
                             "requires <CreateDataFromSpecialTypeId>")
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
                    self.generate(model, project("A", "Plain"), f"Invalid or duplicate <{tag}> in check.Demo.Payload")

    def test_solution_prefix(self):
        client = project("A", "Plain").replace("<project ", '<project SolutionName="Client" ')
        root = self.generate(self.model, client + project("B", "Record"))
        code = (root / "shared/Clientcheck/Demo/Payload.java").read_text(encoding="utf-8")
        self.assertIn("package Clientcheck.Demo;", code)
        self.assertIn("new Clientcheck.Demo.Value()", code)
        self.assertNotIn("class Data ", code)

    def test_only_data_candidate(self):
        model = self.model.replace('name="Value"', 'name="Value" UseData="only"')
        self.generate(model, project("A", "Plain"), "check.Demo.Value is Data-only")
        self.generate(model, project("B", "Record"))
        custom = model.replace("</dynamic>", '<CreateBeanFromSpecialTypeId value="Factory::create"/></dynamic>')
        self.generate(custom, project("A", "Plain"), "check.Demo.Value is Data-only")

    def test_removed_base(self):
        for platform in ("java", "conf+cs+net"):
            for tag, name in (("bean", "Plain"), ("dynamic", "Payload")):
                with self.subTest(platform=platform, tag=tag):
                    model = self.model.replace(f'name="{name}"', f'name="{name}" base="Value"')
                    self.generate(model, project("A", "Plain").replace('platform="java"', f'platform="{platform}"'),
                                  f"{tag}.base is no longer supported at check.Demo.{name}")

    def test_required_factories(self):
        tags = ("GetSpecialTypeIdFromBean", "CreateBeanFromSpecialTypeId", "CreateDataFromSpecialTypeId")
        def model(*selected):
            methods = "".join(f'<{tag} value="Factory::{tag}"/>' for tag in selected)
            return self.model.replace('<value bean="Value:7"/>', methods)

        bean, data = project("A", "Plain"), project("B", "Record")
        self.generate(model(*tags[:2]), bean)
        self.generate(model(tags[0], tags[2]), data)
        self.generate(model(*tags), bean + data)
        for missing in tags:
            with self.subTest(missing=missing):
                self.generate(model(*(tag for tag in tags if tag != missing)), bean + data,
                              f"check.Demo.Payload requires <{missing}>")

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
