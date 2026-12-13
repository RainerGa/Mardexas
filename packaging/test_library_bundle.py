import hashlib
import importlib.util
import os
import json
import shutil
import subprocess
import sys
from pathlib import Path
import tempfile
import unittest
import zipfile


def load(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


bundle = load('library-bundle')
demo = load('run-demo')


class LibraryBundleTest(unittest.TestCase):
    def fixture(self, root):
        for directory, group, artifact, version in (
                ('editor', 'de.richmarkdown', 'RichMarkDownEditor', '1.0.0'),
                ('rich-text-area/rta', 'com.gluonhq', 'rich-text-area', '3.0-RG'),
                ('emoji-noto', 'de.richmarkdown', 'emoji-noto', '1.1.0-mardexas-1'),
                ('plugin-sdk', 'de.richmarkdown', 'plugin-sdk', '1.2.0'),
                ('plugin-runtime', 'de.richmarkdown', 'plugin-runtime', '1.2.0')):
            target = root / directory / 'target'
            target.mkdir(parents=True)
            (target.parent / 'pom.xml').write_text(f'<project><groupId>{group}</groupId><artifactId>{artifact}</artifactId><version>{version}</version></project>')
            with zipfile.ZipFile(target / f'{artifact}-{version}.jar', 'w') as archive:
                for name in ('module-info.class', 'de/richmarkdown/api/EditorPane.class', 'de/richmarkdown/api/EditorMenus.class'):
                    archive.writestr(name, b'bytecode')
        for name in ('README.md', 'LICENSE', 'THIRD-PARTY-NOTICES.md', 'emoji-noto/upstream-source-sha256.json', 'docs/API.md', 'docs/COMMANDS.md',
                     'docs/PACKAGING.md', 'docs/VALIDATION.md', 'docs/PLUGINS.md', 'docs/PLUGIN_ADMIN.md',
                     'docs/PLUGIN_COMPATIBILITY.md', 'docs/PLUGIN_PERFORMANCE.md', 'docs/PLUGIN_EXTENSION_MATRIX.md',
                 'docs/PLUGIN_HOST_ACCEPTANCE.md', 'docs/PLUGIN_PLATFORM_SANDBOXES.md',
                 'docs/PLUGIN_V2_TOOLS.md', 'docs/PLUGIN_V2_WORKSPACE_SERVICES.md',
                     'integration-demos/pom.xml', 'integration-demos/src/main/java/Demo.java',
                     'integration-demos/target/ignored.class', 'plugin-examples/literal-tools/pom.xml',
                     'plugin-examples/literal-tools/manifest.json', 'plugin-examples/literal-tools/src/main/java/example/LiteralTools.java',
                     'plugin-examples/literal-tools/target/ignored.jar', 'editor/target/api-docs/index.html',
                     'packaging/licenses/javafx-25.0.4/ORIGIN.json'):
            target = root / name; target.parent.mkdir(parents=True, exist_ok=True); target.write_text('content')

    def test_repository_all_custom_artifacts_javadoc_demos_notices_and_no_build_outputs(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary); self.fixture(root)
            destination = root / 'dist/library.zip'
            count = bundle.create_bundle(root, destination)
            with zipfile.ZipFile(destination) as archive:
                names = archive.namelist()
                self.assertGreaterEqual(count, 15)
                self.assertIn('Mardexas-library/repository/de/richmarkdown/RichMarkDownEditor/1.0.0/RichMarkDownEditor-1.0.0.pom', names)
                self.assertIn('Mardexas-library/javadoc/index.html', names)
                self.assertIn('Mardexas-library/docs/COMMANDS.md', names)
                self.assertEqual((root / 'emoji-noto/upstream-source-sha256.json').read_bytes(),
                                 archive.read('Mardexas-library/emoji-noto/upstream-source-sha256.json'))
                self.assertIn('Mardexas-library/integration-demos/src/main/java/Demo.java', names)
                self.assertFalse(any('ignored.class' in name or 'ignored.jar' in name for name in names))
                self.assertIn('Mardexas-library/plugin-examples/literal-tools/manifest.json', names)
                self.assertIn('Mardexas-library/docs/PLUGIN_ADMIN.md', names)
                for document in ('PLUGIN_HOST_ACCEPTANCE', 'PLUGIN_PLATFORM_SANDBOXES',
                                 'PLUGIN_V2_TOOLS', 'PLUGIN_V2_WORKSPACE_SERVICES'):
                    self.assertIn(f'Mardexas-library/docs/{document}.md', names)
                self.assertEqual((root / 'docs/PLUGIN_COMPATIBILITY.md').read_bytes(),
                                 archive.read('Mardexas-library/docs/PLUGIN_COMPATIBILITY.md'))
                self.assertEqual(5, sum(name.endswith('.jar') for name in names))
                self.assertEqual(5, sum(name.endswith('.pom') for name in names))
            self.assertFalse(destination.with_suffix('.zip.tmp').exists())

    def test_missing_javadoc_missing_artifact_and_shaded_jar_fail_without_replacing_previous_release(self):
        for broken in ('editor/target/api-docs/index.html', 'emoji-noto/target/emoji-noto-1.1.0-mardexas-1.jar',
                       'docs/PLUGIN_COMPATIBILITY.md', 'API'):
            with self.subTest(broken=broken), tempfile.TemporaryDirectory() as temporary:
                root = Path(temporary); self.fixture(root)
                destination = root / 'release.zip'; destination.write_bytes(b'previous')
                if broken == 'API':
                    with zipfile.ZipFile(root / 'editor/target/RichMarkDownEditor-1.0.0.jar', 'w') as archive:
                        archive.writestr('a.class', b'fat-jar')
                else:
                    (root / broken).unlink()
                with self.assertRaises(ValueError):
                    bundle.create_bundle(root, destination)
                self.assertEqual(b'previous', destination.read_bytes())

    def test_native_consumer_stages_resolved_plugin_dependencies_without_javafx_duplicates(self):
        script = Path(__file__).with_name('build-native-consumer.sh').read_text()
        preparation = script.split("<<'PY'\n", 1)[1].split('\nPY\n', 1)[0]
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.fixture(root)
            shutil.copy2(Path(__file__).with_name('run-demo.py'), root / 'packaging/run-demo.py')
            (root / 'integration-demos/pom.xml').write_text(
                '<project><artifactId>mardexas-integration-demos</artifactId><version>1.0.0</version></project>')
            (root / 'integration-demos/target/mardexas-integration-demos-1.0.0.jar').write_bytes(b'demo')
            inputs = root / 'editor/target/library-input'
            inputs.mkdir()
            dependencies = {'plugin-sdk-1.2.0.jar', 'plugin-runtime-1.2.0.jar', 'gson-2.14.0.jar',
                            'rich-text-area-3.7-RG-SNAPSHOT.jar', 'emoji-noto-1.1.0-mardexas-1.jar'}
            for name in dependencies | {'javafx-controls-25.0.4-linux.jar'}:
                (inputs / name).write_bytes(name.encode())
            metadata = root / 'packaging/native-image/linux/reachability-metadata.json'
            metadata.parent.mkdir(parents=True)
            metadata.write_text(json.dumps({'reflection': [{'type': 'de.richmarkdown.api.EditorPane'},
                                                           {'type': 'java.lang.String'}]}))
            output = root / 'output'
            (output / 'input').mkdir(parents=True)
            (output / 'backend').mkdir()
            result = subprocess.run([sys.executable, '-B', '-c', preparation, str(output)], cwd=root,
                                    capture_output=True, text=True, timeout=15)
            self.assertEqual(0, result.returncode, result.stderr)
            self.assertEqual(dependencies | {'RichMarkDownEditor-1.0.0.jar',
                                             'mardexas-integration-demos-1.0.0.jar'},
                             {p.name for p in (output / 'input').iterdir()})
            self.assertEqual([{'type': 'java.lang.String'}],
                             json.loads((output / 'backend/reachability-metadata.json').read_text())['reflection'])

    def test_external_demo_launcher_uses_platform_module_path_and_forwards_only_arguments(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            for name in ('editor/target/RichMarkDownEditor-1.0.0.jar', 'editor/target/RichMarkDownEditor-1.0.0-fat.jar',
                         'integration-demos/target/mardexas-integration-demos-1.0.0.jar',
                         'editor/target/library-input/javafx-controls-25.0.4-linux.jar'):
                target = root / name; target.parent.mkdir(parents=True, exist_ok=True); target.write_bytes(b'jar')
            for directory, artifact in (('editor', 'RichMarkDownEditor'), ('integration-demos', 'mardexas-integration-demos')):
                (root / directory / 'pom.xml').write_text(f'<project><artifactId>{artifact}</artifactId><version>1.0.0</version></project>')
            command = demo.command(root, ['--case=RIBBON'], root / 'jdk with spaces')
            self.assertIn('jdk with spaces', command[0])
            self.assertEqual('--case=RIBBON', command[-1])
            self.assertEqual('mardexas.integration.demos/de.richmarkdown.demo.IntegrationDemo', command[-2])
            arguments = ['--plugin-hosts', '--store=/path with spaces/packages', '--plugin=example.hosts']
            plugin_command = demo.command(root, arguments, root / 'jdk with spaces')
            self.assertEqual('mardexas.integration.demos/de.richmarkdown.demo.PluginHostDemo', plugin_command[-3])
            self.assertEqual(arguments[1:], plugin_command[-2:])
            self.assertEqual('--plugin-hosts', arguments[0], 'The caller retains its argument list')
            path = command[command.index('--module-path') + 1]
            self.assertEqual(3, len(path.split(os.pathsep)))
            self.assertNotIn('-fat.jar', path)
            (root / 'editor/target/library-input/javafx-controls-25.0.4-linux.jar').unlink()
            with self.assertRaisesRegex(ValueError, 'Missing JavaFX'):
                demo.command(root, [])

class PortableMetadataTest(unittest.TestCase):
    def test_editor_jar_resource_metadata_is_portable_and_covers_editor_assets(self):
        import json
        root = Path(__file__).resolve().parent.parent
        path = root / 'editor/src/main/resources/META-INF/native-image/de.richmarkdown/RichMarkDownEditor/reachability-metadata.json'
        data = json.loads(path.read_text())
        self.assertEqual({'resources'}, set(data))
        resources = data['resources']
        for prefix in ('de/richmarkdown/', 'com/gluonhq/richtextarea/', 'com/gluonhq/emoji/'):
            self.assertIn({'glob': prefix + '**'}, resources)
        for module, prefix in (('RichMarkDownEditor', 'de/richmarkdown/'), ('com.gluonhq.richtextarea', 'com/gluonhq/richtextarea/'), ('com.gluonhq.emoji', 'com/gluonhq/emoji/')):
            self.assertIn({'module': module, 'glob': prefix + '**'}, resources)
        text = path.read_text()
        for forbidden in ('rainer.', 'MainWindow', 'Test', '/home/', 'libglass', 'RichMarkDownEditorApp'):
            self.assertNotIn(forbidden, text)


if __name__ == '__main__':
    unittest.main()
