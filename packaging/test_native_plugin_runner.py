"""Native companion packaging fails atomically and registers only trusted broker data."""
import importlib.util
import os
import platform
import shutil
import sys
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import zipfile


def load(name):
    spec = importlib.util.spec_from_file_location(name.replace('-', '_'), Path(__file__).with_name(name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


builder = load('build-native-plugin-runner')
metadata = load('native-metadata')
verifier = load('verify-native-plugin-runner')


class NativePluginRunnerTest(unittest.TestCase):
    def test_native_probe_rejects_missing_or_linked_companion_before_compilation(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(verifier.subprocess, 'run') as compile_probe:
            root = Path(temporary)
            installation = root / 'installation'
            installation.mkdir()
            with self.assertRaises(ValueError):
                verifier.verify_installation(root / 'jdk', installation)
            companion = root / 'external-runner'
            companion.mkdir()
            for name in ('plugin-sdk.jar', 'plugin-runtime.jar', 'gson.jar'):
                (companion / name).write_bytes(b'trusted')
            (installation / 'plugin-runner').symlink_to(companion, target_is_directory=True)
            with self.assertRaises(ValueError):
                verifier.verify_installation(root / 'jdk', installation)
            compile_probe.assert_not_called()

    def test_linked_legal_notices_survive_filesystems_without_symlinks(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            runtime = root / 'java'
            legal = runtime / 'legal'
            (legal / 'java.base').mkdir(parents=True)
            (legal / 'java.xml').mkdir()
            original = legal / 'java.base/LICENSE'
            original.write_bytes(b'Original runtime license\n')
            alias = legal / 'java.xml/LICENSE'
            alias.symlink_to(Path('..') / 'java.base' / 'LICENSE')
            builder.materialize_legal_notices(runtime)
            self.assertFalse(alias.is_symlink())
            self.assertEqual(original.read_bytes(), alias.read_bytes())
            # Never materialize an external file into a distribution.
            alias.unlink()
            external = root / 'external'
            external.write_bytes(b'not a runtime notice')
            alias.symlink_to(external)
            with self.assertRaises(ValueError):
                builder.materialize_legal_notices(runtime)
            self.assertTrue(alias.is_symlink())

    @unittest.skipUnless(sys.platform.startswith('linux') and platform.machine() == 'x86_64', 'Linux x64 linker prerequisite')
    def test_missing_linker_dependency_stops_before_maven_or_native_compilation(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            (root / 'packaging/native-image/linux').mkdir(parents=True)
            (root / 'packaging/native-image/linux-sw').mkdir()
            for name in ('linux', 'linux-sw'):
                (root / ('packaging/native-image/' + name + '/reachability-metadata.json')).write_text('{}')
            (root / 'editor').mkdir()
            (root / 'editor/pom.xml').write_text('<version>1.2.0</version>\n')
            script = root / 'packaging/build-native-image.sh'
            shutil.copyfile(Path(__file__).with_name('build-native-image.sh'), script)
            tools = root / 'jdk/bin'
            tools.mkdir(parents=True)
            for name, body in (('native-image', 'echo native-image'),
                               ('cc', 'printf "%s\\n" "${LIBRARY_PATH-unset}" "$@" > "' + str(root / 'cc-arguments') + '"\nexit 1'),
                               ('mvn', 'touch "' + str(root / 'maven-started') + '"')):
                command = tools / name
                command.write_text('#!/bin/sh\n' + body + '\n')
                command.chmod(0o755)
            library = root / 'SDK libraries'
            library.mkdir()
            env = dict(os.environ, GRAALVM_HOME=str(tools.parent), JAVAFX_PLATFORM='linux',
                       NATIVE_LIBRARY_DIR=str(library), LIBRARY_PATH='/environment/only',
                       NATIVE_WORK_DIR=str(root / 'work'), PATH=str(tools) + os.pathsep + os.environ['PATH'])
            result = subprocess.run(['bash', str(script)], env=env, capture_output=True, text=True, timeout=15)
            self.assertEqual(1, result.returncode, result.stdout + result.stderr)
            self.assertIn('zlib development files', result.stderr)
            self.assertFalse((root / 'maven-started').exists())
            arguments = (root / 'cc-arguments').read_text().splitlines()
            self.assertEqual('unset', arguments[0])
            self.assertIn('-L' + str(library), arguments)

    @unittest.skipUnless(sys.platform.startswith('linux') and platform.machine() == 'x86_64', 'Linux x64 preflight')
    def test_native_preflight_rejects_bad_toolchain_and_missing_inputs_without_building(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            script = root / 'packaging/build-native-image.sh'
            script.parent.mkdir()
            shutil.copyfile(Path(__file__).with_name(script.name), script)
            (root / 'editor').mkdir()
            (root / 'editor/pom.xml').write_text('<version>1.2.0</version>\n')
            for name in ('linux', 'linux-sw', 'common'):
                directory = script.parent / 'native-image' / name
                directory.mkdir(parents=True)
                (directory / 'reachability-metadata.json').write_text('{"reflection":[{"type":"App"}]}')
            (script.parent / 'check-linux-sandbox.sh').write_text('echo sandbox-checked\n')
            tools = root / 'jdk/bin'
            tools.mkdir(parents=True)
            for name in ('cc', 'java', 'javac', 'jlink', 'xauth', 'Xvfb', 'xvfb-run', 'native-image', 'mvn'):
                command = tools / name
                body = {'native-image': 'echo "native-image $VERSION"',
                        'mvn': 'touch "$NATIVE_WORK_DIR/maven-started"'}.get(name, 'exit 0')
                command.write_text('#!/bin/sh\n' + body + '\n')
                command.chmod(0o755)
            env = dict(os.environ, GRAALVM_HOME=str(tools.parent), JAVAFX_PLATFORM='linux', APP_VERSION='1.2.0',
                       NATIVE_LIBRARY_DIR='', NATIVE_WORK_DIR=str(root / 'work'), VERSION='21',
                       PATH=str(tools) + os.pathsep + os.environ['PATH'])

            def preflight(code, expected):
                result = subprocess.run(['bash', str(script), '--preflight'], env=env,
                                        capture_output=True, text=True, timeout=15)
                self.assertEqual(code, result.returncode, result.stdout + result.stderr)
                self.assertIn(expected, result.stdout + result.stderr)
                self.assertFalse((root / 'work/maven-started').exists())

            preflight(1, 'Expected GraalVM Native Image 25')
            env['VERSION'] = '25.0.2'
            preflight(1, 'rich-text-area submodule')
            rta = root / 'rich-text-area/rta'
            rta.mkdir(parents=True)
            (rta / 'pom.xml').touch()
            preflight(0, 'Native preflight OK')
            (script.parent / 'native-image/common/reachability-metadata.json').write_text('{}')
            preflight(1, 'Empty Native Image metadata')

    def test_failed_runtime_link_leaves_no_installable_partial_companion(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            source = root / 'input'
            source.mkdir()
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar'):
                (source / name).write_bytes(b'trusted')
            target = root / 'output/plugin-runner'
            with patch.object(builder.subprocess, 'run', side_effect=subprocess.CalledProcessError(1, 'jlink')):
                with self.assertRaises(subprocess.CalledProcessError):
                    builder.build(root / 'jdk', source, target)
            self.assertFalse(target.exists())
            self.assertEqual([], list(target.parent.iterdir()))
            target.mkdir()
            marker = target / 'existing'
            marker.write_bytes(b'preserve')
            with self.assertRaises(ValueError):
                builder.build(root / 'jdk', source, target)
            self.assertEqual(b'preserve', marker.read_bytes())

    def test_native_metadata_retains_sdk_records_and_guard_without_registering_plugin_bytecode(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            with zipfile.ZipFile(root / 'plugin-sdk-1.5.0.jar', 'w') as archive:
                archive.writestr('de/richmarkdown/plugins/PluginRenderers$Result.class', b'')
                archive.writestr('module-info.class', b'')
            with zipfile.ZipFile(root / 'plugin-runtime-1.5.0.jar', 'w') as archive:
                archive.writestr('de/richmarkdown/plugins/runtime/PluginRunner.class', b'')
            data = metadata.plugin_metadata(root)
            self.assertEqual(['de.richmarkdown.plugins.PluginRenderers$Result', 'java.lang.Record'],
                             [entry['type'] for entry in data['reflection']])
            self.assertTrue(data['reflection'][0]['allDeclaredConstructors'])
            self.assertEqual({'type': 'java.lang.Record', 'allDeclaredFields': True}, data['reflection'][1])
            self.assertEqual([{'glob': 'de/richmarkdown/plugins/runtime/native/' + name}
                              for name in ('libmardexas-sandbox.so', 'mardexas-sandbox.dll', 'mardexas-sandbox.exe')],
                             data['resources'])
            with zipfile.ZipFile(root / 'javafx-graphics-25-test.jar', 'w') as archive:
                archive.writestr('com/sun/javafx/font/freetype/FTFactory.class', b'')
            desktop = metadata.metadata(root, 'linux')
            for entry in data['resources']:
                self.assertIn({'module': 'de.richmarkdown.plugins.runtime', **entry}, desktop['resources'])


if __name__ == '__main__':
    unittest.main()
