"""The linked image needs exactly one unchanged SDK, broker and JSON runner JAR."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('plugin_runner', Path(__file__).with_name('copy-plugin-runner.py'))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


class PluginRunnerCopyTest(unittest.TestCase):
    def test_copies_only_required_components_without_changing_bytes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'input'
            source.mkdir()
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar', 'unrelated.jar'):
                (source / name).write_bytes(name.encode())
            output = root / 'runner'
            runner.copy_runner(source, output)
            self.assertEqual({'plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar'}, {path.name for path in output.iterdir()})
            for path in output.iterdir():
                self.assertEqual((source / path.name).read_bytes(), path.read_bytes())
            with self.assertRaises(ValueError):
                runner.copy_runner(source, output)

    def test_rejects_missing_ambiguous_or_linked_artifacts_before_copying(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar'):
                (root / name).write_bytes(b'jar')
            with self.assertRaises(ValueError):
                runner.copy_runner(root, root / 'missing')
            (root / 'gson-2.jar').write_bytes(b'jar')
            (root / 'gson-3.jar').write_bytes(b'jar')
            with self.assertRaises(ValueError):
                runner.copy_runner(root, root / 'ambiguous')
            (root / 'gson-3.jar').unlink()
            (root / 'gson-2.jar').unlink()
            (root / 'gson-2.jar').symlink_to(root / 'plugin-sdk-1.jar')
            with self.assertRaises(ValueError):
                runner.copy_runner(root, root / 'linked')


if __name__ == '__main__':
    unittest.main()
