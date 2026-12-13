"""Prevent a copied CI provisioning command from changing a developer host."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


@unittest.skipUnless(sys.platform.startswith('linux') and shutil.which('bash'), 'Linux Bash is required')
class LinuxReleaseSetupTest(unittest.TestCase):
    def test_refuses_non_ci_or_incomplete_ci_environment_before_sudo(self):
        script = Path(__file__).with_name('setup-linux-release-ci.sh')
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            marker = root / 'sudo-called'
            sudo = root / 'sudo'
            sudo.write_text('#!/bin/sh\ntouch "$CI_SETUP_TEST_MARKER"\nexit 99\n')
            sudo.chmod(0o755)
            output = root / 'environment'
            output.write_text('existing=value\n')
            environment = {key: value for key, value in os.environ.items()
                           if key not in ('GITHUB_ACTIONS', 'RUNNER_OS', 'GITHUB_ENV')}
            environment.update(PATH=str(root) + os.pathsep + os.environ.get('PATH', ''),
                               CI_SETUP_TEST_MARKER=str(marker), GITHUB_ACTIONS='true',
                               RUNNER_OS='Linux', GITHUB_ENV=str(output))
            for overrides in ({'GITHUB_ACTIONS': ''}, {'GITHUB_ACTIONS': 'false'},
                              {'RUNNER_OS': 'Windows'}, {'GITHUB_ENV': ''}):
                with self.subTest(environment=overrides):
                    result = subprocess.run(['bash', str(script)], env=environment | overrides,
                                            capture_output=True, text=True, timeout=10)
                    self.assertEqual(2, result.returncode)
                    self.assertIn('only for Linux GitHub Actions', result.stderr)
                    self.assertFalse(marker.exists())
                    self.assertEqual('existing=value\n', output.read_text())


if __name__ == '__main__':
    unittest.main()
