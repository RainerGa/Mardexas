#!/usr/bin/env python3
"""Exercise installation discovery and a signed Java plugin in a Windows or Linux distribution.

The fixture is compiled into a temporary directory, never shipped with the app.
No system administrator policy or application profile is changed.
"""
import argparse
import os
import re
from pathlib import Path
import subprocess
import tempfile

PROJECT = Path(__file__).resolve().parent.parent
PROBE = 'de.richmarkdown.plugins.runtime.PluginInstallationProbe'
MODULE = 'de.richmarkdown.plugins.runtime'


def verify(java, javac, *, fat_jar=None, runner_dir=None, flatpak_app=None, timeout=180):
    if (fat_jar is None) == (runner_dir is None):
        raise ValueError('Choose exactly one FAT JAR or linked runner directory')
    if fat_jar is not None:
        if not fat_jar.is_file() or fat_jar.is_symlink():
            raise ValueError('Expected a regular FAT JAR')
        classpath = [fat_jar.resolve()]
    else:
        classpath = []
        for component in ('plugin-sdk', 'plugin-runtime', 'gson'):
            matches = list(runner_dir.glob(component + '-*.jar'))
            if len(matches) != 1 or not matches[0].is_file() or matches[0].is_symlink():
                raise ValueError(f'Expected one regular {component} runner JAR')
            classpath.append(matches[0].resolve())
    persistent = None
    if flatpak_app is not None:
        if fat_jar is not None or not re.fullmatch(r'[A-Za-z][A-Za-z0-9_-]*(?:\.[A-Za-z][A-Za-z0-9_-]*){2,}', flatpak_app):
            raise ValueError('Flatpak acceptance requires a linked runner and an application ID')
        persistent = Path.home() / '.var/app' / flatpak_app / 'cache'
        persistent.mkdir(parents=True, exist_ok=True)
        persistent = persistent.resolve(strict=True)
    sources = PROJECT / 'plugin-runtime/src/test/java/de/richmarkdown/plugins/runtime'
    with tempfile.TemporaryDirectory(prefix='mardexas-runner-check-', dir=persistent) as temporary:
        directory = Path(temporary)
        compiled = directory / 'probe'
        compiled.mkdir()
        subprocess.run([str(javac), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=2',
                        '--release', '25', '-encoding', 'UTF-8', '-classpath', os.pathsep.join(map(str, classpath)),
                        '-d', str(compiled), *[str(sources / (name + '.java')) for name in
                        ('PluginInstallationProbe', 'TestPackages', 'FixturePlugin', 'FixtureServicesPluginV2')]], check=True, timeout=60)
        launcher = [str(java)] if flatpak_app is None else ['flatpak', '--user', 'run', '--command=' + str(java), flatpak_app]
        command = [*launcher, '-Xms64m', '-Xmx256m', '-XX:MaxDirectMemorySize=128m',
                   '-XX:ActiveProcessorCount=2']
        if fat_jar is not None:
            command += ['-classpath', os.pathsep.join(map(str, [*classpath, compiled])), PROBE]
        else:
            command += ['--patch-module', MODULE + '=' + str(compiled), '-m', MODULE + '/' + PROBE]
        command.append(str(directory / 'work'))
        child = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        try:
            output, _ = child.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            # Give the probe's shutdown hook time to stop its owned sandbox unit.
            child.terminate()
            try:
                output, _ = child.communicate(timeout=15)
            except subprocess.TimeoutExpired:
                child.kill()
                output, _ = child.communicate()
            raise RuntimeError('Plugin installation probe timed out\n' + output) from None
        if child.returncode != 0 or 'PLUGIN_INSTALLATION_OK' not in output.splitlines() or 'PLUGIN_INSTALLATION_V2_OK' not in output.splitlines():
            raise RuntimeError('Plugin installation probe failed\n' + output)
        print(output, end='')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--javac', type=Path, required=True)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--fat-jar', type=Path)
    mode.add_argument('--runner-dir', type=Path)
    parser.add_argument('--flatpak-app', help='Probe this installed user Flatpak, using persistent home storage')
    args = parser.parse_args()
    if os.name not in ('nt', 'posix'):
        parser.error('This probe requires a Windows or Linux sandbox backend')
    verify(args.java, args.javac, fat_jar=args.fat_jar, runner_dir=args.runner_dir, flatpak_app=args.flatpak_app)


if __name__ == '__main__':
    main()
