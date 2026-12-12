"""Check the standalone launch contract without modifying build or IDE outputs."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET


SCRIPT = Path(__file__).resolve().parents[1] / "editor/start.sh"
OUTPUT = "-Dmardexas.build.directory=${project.basedir}/target/standalone"


class StartTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="mardexas start ")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.project = self.root / "checkout with spaces"
        (self.project / "editor").mkdir(parents=True)
        shutil.copyfile(SCRIPT, self.project / "editor/start.sh")
        self.log = self.root / "calls.jsonl"
        home = self.root / "jdk"
        (home / "bin").mkdir(parents=True)
        java = home / "bin/java"
        java.write_text('#!/bin/sh\necho \'openjdk version "25.0.4"\' >&2\n')
        java.chmod(0o755)
        maven = self.root / "maven executable"
        maven.write_text("#!/usr/bin/env python3\nimport json, os, sys\n"
                         "from pathlib import Path\n"
                         "cache = next((Path(a.split('=', 1)[1]) for a in sys.argv[1:] "
                         "if a.startswith('-Dmardexas.javafx.cachedir=')), None)\n"
                         "if cache is not None:\n"
                         "    assert cache.is_dir()\n"
                         "    assert cache.stat().st_mode & 0o777 == 0o700\n"
                         "    (cache / 'native-library.so').write_bytes(b'loaded')\n"
                         "with open(os.environ['START_TEST_LOG'], 'a') as log:\n"
                         "    log.write(json.dumps(sys.argv[1:]) + '\\n')\n"
                         "sys.exit(int(os.environ.get('START_TEST_LAUNCH_EXIT' if cache "
                         "else 'START_TEST_EXIT', '0')))\n")
        maven.chmod(0o755)
        self.env = dict(os.environ, JAVA_HOME=str(home), MVN=str(maven),
                        START_TEST_LOG=str(self.log))

    def run_start(self):
        return subprocess.run(['bash', str(self.project / 'editor/start.sh')],
                              cwd=self.root, env=self.env, text=True, capture_output=True)

    def calls(self):
        return [json.loads(line) for line in self.log.read_text().splitlines()]

    def test_build_and_launch_share_isolated_per_module_outputs(self):
        result = self.run_start()
        self.assertEqual(result.returncode, 0, result.stderr)
        build, launch = self.calls()
        for call in (build, launch):
            self.assertEqual(call.count(OUTPUT), 1)
        self.assertEqual(build[:2], ['-f', str(self.project / 'pom.xml')])
        self.assertIn('-am', build)
        self.assertEqual(build[-2:], ['clean', 'install'])
        self.assertEqual(launch[:2], ['-f', str(self.project / 'editor/pom.xml')])
        self.assertEqual(launch[-1], 'javafx:run')

    def test_failed_build_never_launches_old_classes(self):
        self.env['START_TEST_EXIT'] = '7'
        result = self.run_start()
        self.assertEqual(result.returncode, 7)
        self.assertEqual(len(self.calls()), 1)

    def test_launches_have_private_local_caches_removed_after_exit(self):
        # A caller's TMPDIR may itself point to a shared checkout.
        self.env['TMPDIR'] = str(self.project)
        caches = []
        for _ in range(2):
            result = self.run_start()
            self.assertEqual(result.returncode, 0, result.stderr)
            launch = self.calls()[-1]
            cache = Path(next(a.split('=', 1)[1] for a in launch
                              if a.startswith('-Dmardexas.javafx.cachedir=')))
            self.assertEqual(cache.parent, Path('/tmp'))
            self.assertFalse(cache.exists())
            caches.append(cache)
        self.assertNotEqual(caches[0], caches[1])

    def test_failed_application_preserves_exit_code_and_removes_cache(self):
        self.env['START_TEST_LAUNCH_EXIT'] = '134'
        result = self.run_start()
        self.assertEqual(result.returncode, 134, result.stderr)
        cache = next(a.split('=', 1)[1] for a in self.calls()[-1]
                     if a.startswith('-Dmardexas.javafx.cachedir='))
        self.assertFalse(Path(cache).exists())

    def test_javafx_plugin_passes_configurable_cache_to_application_jvm(self):
        ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
        pom = ET.parse(SCRIPT.parent / 'pom.xml')
        plugin = next(p for p in pom.findall('.//m:build/m:plugins/m:plugin', ns)
                      if p.findtext('m:artifactId', namespaces=ns) == 'javafx-maven-plugin')
        options = [o.text for o in plugin.findall('m:configuration/m:options/m:option', ns)]
        self.assertIn('-Djavafx.cachedir=${mardexas.javafx.cachedir}', options)


if __name__ == '__main__':
    unittest.main()
