"""Regression checks for the exact coverage boundary and cross-platform merge."""

import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET


spec = importlib.util.spec_from_file_location("coverage_check", Path(__file__).with_name("check-coverage.py"))
coverage = importlib.util.module_from_spec(spec)
spec.loader.exec_module(coverage)


class CoverageTest(unittest.TestCase):
    def test_strict_ratios_and_independent_branch_requirement(self):
        report = ET.fromstring("""
            <package>
              <counter type="LINE" covered="90" missed="10"/>
              <counter type="BRANCH" covered="8999" missed="1001"/>
            </package>""")
        self.assertEqual(["tables LINE", "tables BRANCH"], coverage.check("tables", report, {"LINE", "BRANCH"}))
        report.find("counter").set("covered", "91")
        self.assertEqual([], coverage.check("editor", report, {"LINE"}))
        self.assertEqual(["tables BRANCH"], coverage.check("tables", report, {"LINE", "BRANCH"}))

    def test_module_descriptor_compares_declaration_instead_of_constant_pool(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            source = root / "module-info.java"
            source.write_text("module sample { requires java.net.http; }")
            for name, options in (("one", []), ("two", ["-g:none"])):
                output = root / name
                subprocess.run(["javac", *options, "-d", str(output), str(source)], check=True)
                (output / "Example.class").write_bytes(b"identical")
            first = coverage.class_hashes(root / "one")
            second = coverage.class_hashes(root / "two")
            self.assertNotEqual((root / "one/module-info.class").read_bytes(),
                                (root / "two/module-info.class").read_bytes())
            self.assertEqual(first, second)
            source.write_text("module sample { requires java.compiler; }")
            subprocess.run(["javac", "-d", str(root / "two"), str(source)], check=True)
            self.assertNotEqual(first, coverage.class_hashes(root / "two"))

    def test_requires_matching_class_trees_and_both_execution_files(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            for platform in ("ubuntu-24.04", "windows-2025"):
                directory = root / platform
                classes = directory / "classes"
                classes.mkdir(parents=True)
                (classes / "Example.class").write_bytes(b"identical")
                (directory / "jacoco.exec").write_bytes(b"test")
                reports = directory / "surefire-reports"
                reports.mkdir()
                cases = ["installedBackendRunsBothSignedContracts"]
                if platform == "windows-2025":
                    cases.extend(["windowsDeniesHostFilesLoopbackAndChildProcessesAndTerminatesThreadExhaustion",
                                  "windowsCleanupWaitsForTransientLocksButRejectsPersistentOnes",
                                  "windowsPolicyCannotBeEstablishedByUserOwnedFiles"])
                else:
                    cases.extend(["installationProbeExercisesCurrentRichBinaryAndStoredModelContracts",
                                  "isolatesFilesystemNetworkAndProcessesAndBrokersAuthorizedEdits",
                                  "containsMemoryThreadAndTemporaryStorageExhaustionAndReusesOnlyTerminatedSlots",
                                  "killsHungAndCrashedPluginsAndRejectsOverlap"])
                suite = ET.Element("testsuite")
                for name in cases:
                    ET.SubElement(suite, "testcase", name=name)
                report = reports / "TEST-de.richmarkdown.plugins.runtime.PlatformSandboxTest.xml"
                ET.ElementTree(suite).write(report)
            coverage.validate_runtime_inputs(root)
            ET.SubElement(suite.find("testcase"), "skipped")
            ET.ElementTree(suite).write(report)
            with self.assertRaisesRegex(SystemExit, "missing successful sandbox tests"):
                coverage.validate_runtime_inputs(root)
            suite.find("testcase").clear()
            suite.find("testcase").set("name", "installedBackendRunsBothSignedContracts")
            ET.ElementTree(suite).write(report)
            windows = root / "windows-2025"
            example = windows / "classes/Example.class"
            example.write_bytes(b"changed")
            with self.assertRaisesRegex(SystemExit, "differ"):
                coverage.validate_runtime_inputs(root)
            example.write_bytes(b"identical")
            (windows / "jacoco.exec").unlink()
            with self.assertRaisesRegex(SystemExit, "Missing JaCoCo"):
                coverage.validate_runtime_inputs(root)


if __name__ == "__main__":
    unittest.main()
