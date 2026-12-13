"""Distribution checks must use shipped classes and fail on incomplete or hung runners."""
import importlib.util
from pathlib import Path, PurePosixPath
import subprocess
import tempfile
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location('verify_plugin_runner', Path(__file__).with_name('verify-plugin-runner.py'))
probe = importlib.util.module_from_spec(spec)
spec.loader.exec_module(probe)


class PluginDistributionCheckTest(unittest.TestCase):
    def test_installed_flatpak_probe_uses_persistent_home_and_effective_manifest_permissions(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(probe.subprocess, 'run'), patch.object(probe.subprocess, 'Popen') as launch:
            root = Path(temporary)
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar'):
                (root / name).write_bytes(b'jar')
            child = launch.return_value
            child.returncode = 0
            child.communicate.return_value = ('PLUGIN_INSTALLATION_OK\nPLUGIN_INSTALLATION_V2_OK\n', None)
            with patch.object(probe.Path, 'home', return_value=root):
                probe.verify(PurePosixPath('/app/opt/mardexas/lib/runtime/bin/java'), Path('javac'),
                             runner_dir=root, flatpak_app='io.github.rainerga.Mardexas')
            command = launch.call_args.args[0]
            self.assertEqual(['flatpak', '--user', 'run', '--command=/app/opt/mardexas/lib/runtime/bin/java',
                              'io.github.rainerga.Mardexas'], command[:5])
            expected_cache = (root / '.var/app/io.github.rainerga.Mardexas/cache').resolve(strict=True)
            self.assertEqual(expected_cache, Path(command[-1]).parent.parent)
            self.assertFalse(any(value.startswith(('--filesystem=', '--talk-name=')) for value in command))

    def test_incomplete_or_ambiguous_distribution_never_launches_java(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(probe.subprocess, 'run') as compile_probe:
            root = Path(temporary)
            with self.assertRaises(ValueError):
                probe.verify(Path('java'), Path('javac'), runner_dir=root)
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar', 'gson-3.jar'):
                (root / name).write_bytes(b'jar')
            with self.assertRaises(ValueError):
                probe.verify(Path('java'), Path('javac'), runner_dir=root)
            compile_probe.assert_not_called()

    def test_fat_probe_uses_only_shipped_classes_and_requires_success_marker_and_exit(self):
        with tempfile.TemporaryDirectory() as temporary:
            jar = Path(temporary) / 'app.jar'
            jar.write_bytes(b'jar')
            for code, output, accepted in ((0, 'PLUGIN_INSTALLATION_OK\nPLUGIN_INSTALLATION_V2_OK\n', True),
                                           (0, 'PLUGIN_INSTALLATION_OK\n', False),
                                           (0, 'PLUGIN_INSTALLATION_V2_OK\n', False),
                                           (0, 'missing\n', False), (1, 'PLUGIN_INSTALLATION_OK\n', False)):
                with self.subTest(code=code, output=output), patch.object(probe.subprocess, 'run'), patch.object(probe.subprocess, 'Popen') as launch:
                    child = launch.return_value
                    child.returncode = code
                    child.communicate.return_value = (output, None)
                    if accepted:
                        probe.verify(Path('java'), Path('javac'), fat_jar=jar)
                    else:
                        with self.assertRaises(RuntimeError):
                            probe.verify(Path('java'), Path('javac'), fat_jar=jar)
                    command = launch.call_args.args[0]
                    self.assertIn(probe.PROBE, command)
                    self.assertTrue(command[command.index('-classpath') + 1].startswith(str(jar.resolve())))
                    self.assertNotIn('--module-path', command)

    def test_timeout_allows_shutdown_cleanup_before_forced_termination(self):
        with tempfile.TemporaryDirectory() as temporary, patch.object(probe.subprocess, 'run'), patch.object(probe.subprocess, 'Popen') as launch:
            root = Path(temporary)
            for name in ('plugin-sdk-1.jar', 'plugin-runtime-1.jar', 'gson-2.jar'):
                (root / name).write_bytes(b'jar')
            child = launch.return_value
            child.communicate.side_effect = [subprocess.TimeoutExpired('java', 1), ('stopped', None)]
            with self.assertRaisesRegex(RuntimeError, 'timed out'):
                probe.verify(Path('java'), Path('javac'), runner_dir=root, timeout=1)
            child.terminate.assert_called_once()
            child.kill.assert_not_called()
            self.assertEqual(15, child.communicate.call_args.kwargs['timeout'])
            command = launch.call_args.args[0]
            self.assertIn('--patch-module', command)
            self.assertIn(probe.MODULE + '/' + probe.PROBE, command)
            self.assertNotIn('-classpath', command)


if __name__ == '__main__':
    unittest.main()
