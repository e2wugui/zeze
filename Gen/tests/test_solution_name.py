"""Run with python Gen/tests/test_solution_name.py after publishing Gen."""
import ast
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path


GEN = Path(__file__).resolve().parents[2] / "publish" / "Gen.exe"


class SolutionNameTest(unittest.TestCase):
    def generate(self, xml, error=None, library=None):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        root = Path(temp.name)
        if library:
            (root / "lib.xml").write_text(library, encoding="utf-8")
        (root / "test.xml").write_text(xml, encoding="utf-8")
        result = subprocess.run([GEN, "test.xml"], cwd=root, stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, timeout=30)
        log = result.stdout.decode(errors="replace")
        if error:
            self.assertNotEqual(result.returncode, 0, log)
            self.assertIn(error, log)
        else:
            self.assertEqual(result.returncode, 0, log)
        return root

    def test_dotted_solution(self):
        platforms = ("java", "conf+cs", "simplecs", "conf+cs+net", "cxx", "ts", "python", "luaclient")
        projects = "".join(f"""
            <project name="Test{platform.replace('+', '')}" platform="{platform}"
                     GenDir="{platform}/gen" SrcDir="{platform}/src">
                <service name="Net" handle="server,clientscript"><module ref="Demo"/></service>
                <bean ref="com.comp.project.RootBean"/>
            </project>""" for platform in platforms)
        root = self.generate(f"""
            <solution name="com.comp.project" ModuleIdAllowRanges="101-102">
                <bean name="RootBean"/>
                <module name="Demo" id="101">
                    <bean name="Value"><variable id="1" name="Item" type="int"/></bean>
                    <protocol name="Hello" handle="server,clientscript" argument="Value"/>
                </module>
                {projects}
            </solution>""")

        def check(path, *fragments):
            code = (root / path).read_text(encoding="utf-8")
            for fragment in fragments:
                self.assertIn(fragment, code, path)

        pkg = "com/comp/project"
        check(f"java/src/{pkg}/App.java", "package com.comp.project;", "ModuleDemo com_comp_project_Demo;")
        check(f"java/gen/{pkg}/Demo/Value.java", "TYPEID = 442640680868993724L")
        for platform in ("conf+cs", "simplecs", "conf+cs+net"):
            check(f"{platform}/gen/{pkg}/Demo/Value.cs", "namespace com.comp.project.Demo")
        check(f"conf+cs+net/gen/{pkg}/App.cs", "ModuleDemo com_comp_project_Demo")
        check(f"cxx/gen/{pkg}/App.h", 'include "com/comp/project/Net.h"', "namespace com::comp::project",
              "com::comp::project::Demo::ModuleDemo> com_comp_project_Demo")
        check(f"cxx/gen/{pkg}/Demo/Value.cpp", 'include "Gen/com/comp/project/Demo/Value.hpp"',
              "namespace com {\nnamespace comp {\nnamespace project {")
        check(f"ts/gen/{pkg}/gen.ts", "from '../../../Zeze/zeze'", "class com_comp_project_Demo_Value")
        check(f"ts/gen/{pkg}/App.ts", "from './Demo/ModuleDemo'")
        check(f"ts/gen/{pkg}/Demo/ModuleDemo.ts", "from '../../../../Zeze/zeze'", "from '../gen'", "from '../App'")
        for file in (root / "python").rglob("*.py"):
            ast.parse(file.read_text(encoding="utf-8"), filename=str(file))
        check(f"python/gen/{pkg}/TestpythonApp.py", "import com.comp.project", "self.com_comp_project_Demo")
        check(f"python/gen/{pkg}/Demo/Hello.py", "import gen.com as com", "com.comp.project.Demo.Value()")
        check("luaclient/gen/message.lua", "message.com = {}\nmessage.com.comp = {}\nmessage.com.comp.project = require",
              'message.com.comp.project.Demo = require "msg.com.comp.project.Demo"')
        check("luaclient/gen/message_init.lua", "message_init.com = message.com")
        check(f"luaclient/gen/{pkg}.lua", "local com_comp_project = {}")
        check(f"luaclient/gen/__msgmeta__/{pkg}Meta.lua", "local com_comp_project =")

    def test_imported_solution_and_nested_module(self):
        library = """
            <solution name="org.shared" ModuleIdAllowRanges="201-202">
                <bean name="Shared"/>
                <module name="Outer" id="201">
                    <module name="Inner" id="202"><bean name="Extra"/></module>
                </module>
            </solution>"""
        projects = "".join(f"""
            <project name="P{p}" platform="{p}" GenDir="{p}/gen" SrcDir="{p}/src">
                <module ref="Demo"/>
                <module ref="org.shared.Outer.Inner"/>
            </project>""" for p in ("python", "ts", "luaclient"))
        root = self.generate(f"""
            <solution name="com.comp.project" ModuleIdAllowRanges="101">
                <import file="lib.xml"/>
                <module name="Demo" id="101">
                    <bean name="Local"><variable id="1" name="Ref" type="org.shared.Shared"/></bean>
                </module>
                {projects}
            </solution>""", library=library)
        # Exercise actual package imports and the generated cross-solution constructor.
        subprocess.run([sys.executable, "-B", "-c", """
import sys
sys.path[:0] = ['.', 'src', sys.argv[1]]
import gen
assert isinstance(gen.com.comp.project.Demo.Local().Ref, gen.org.shared.Shared)
from org.shared.Outer.Inner.ModuleInner import ModuleInner
""", str(GEN.parents[1] / "python")], cwd=root / "python", check=True, timeout=30)
        lua = (root / "luaclient/gen/message.lua").read_text(encoding="utf-8")
        self.assertIn('message.org.shared = require "msg.org.shared"', lua)
        self.assertIn("message.org.shared.__reg__()", lua)
        self.assertNotIn("message.com.comp.project.__reg__()", lua)
        self.assertIn("message.org.shared.Outer = {}", lua)
        ts = (root / "ts/gen/org/shared/Outer/Inner/ModuleInner.ts").read_text(encoding="utf-8")
        self.assertIn("import App from '../../../../com/comp/project/App'", ts)

    def test_invalid_segments(self):
        for name in (".app", "app.", "com..app", "com.class.app", "com.1app", "com._app", "com.app_.test"):
            with self.subTest(name=name):
                self.generate(f'<solution name="{name}" ModuleIdAllowRanges="101"/>', error=name)
        self.generate('<solution name="com.app" ModuleIdAllowRanges="101">'
                      '<module name="bad.module" id="101"/></solution>', error="bad.module")


if __name__ == "__main__":
    unittest.main()
