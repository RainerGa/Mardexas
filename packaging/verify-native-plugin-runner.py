#!/usr/bin/env python3
"""Compile a test-only native broker and exercise the distribution's actual Java companion.

The test executable and signed fixture are temporary and are never shipped.
Run serially with packaging and other validation; the builder uses two CPUs/4 GiB heap.
"""
import argparse
import importlib.util
import json
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import uuid

PROJECT = Path(__file__).resolve().parent.parent
PROBE = 'de.richmarkdown.plugins.runtime.PluginInstallationProbe'
spec = importlib.util.spec_from_file_location('native_metadata', Path(__file__).with_name('native-metadata.py'))
metadata = importlib.util.module_from_spec(spec)
spec.loader.exec_module(metadata)


def verify(java_home, executable, c_library_path=None):
    if not executable.is_file():
        raise ValueError('Native application missing')
    verify_installation(java_home, executable.resolve().parent, c_library_path)


def verify_installation(java_home, installation, c_library_path=None):
    """Exercise a companion using an actual test-only native broker; no GUI packaging claim."""
    installation = installation.resolve(strict=True)
    runner = installation / 'plugin-runner'
    jars = [runner / (name + '.jar') for name in ('plugin-sdk', 'plugin-runtime', 'gson')]
    if runner.is_symlink() or any(not jar.is_file() or jar.is_symlink() for jar in jars):
        raise ValueError('Native Java runner incomplete')
    sources = PROJECT / 'plugin-runtime/src/test/java/de/richmarkdown/plugins/runtime'
    with tempfile.TemporaryDirectory(prefix='mardexas-native-probe-', dir=installation.parent) as temporary:
        directory = Path(temporary)
        compiled = directory / 'classes'
        compiled.mkdir()
        classpath = os.pathsep.join(map(str, jars))
        subprocess.run([str(java_home / ('bin/javac.exe' if os.name == 'nt' else 'bin/javac')), '-J-Xmx256m', '-J-XX:ActiveProcessorCount=2',
                        '--release', '25', '-encoding', 'UTF-8', '-classpath', classpath,
                        '-d', str(compiled), *[str(sources / (name + '.java')) for name in
                        ('PluginInstallationProbe', 'TestPackages', 'FixturePlugin', 'FixtureServicesPluginV2')]], check=True, timeout=60)
        configuration = directory / 'config'
        configuration.mkdir()
        data = metadata.plugin_metadata(runner)
        data['resources'].extend({'glob': 'de/richmarkdown/plugins/runtime/' + name + '.class'} for name in ('FixturePlugin', 'FixtureServicesPluginV2'))
        (configuration / 'reachability-metadata.json').write_text(json.dumps(data), encoding='utf-8')
        output_base = directory / 'probe'
        binary = output_base.with_suffix('.exe') if os.name == 'nt' else output_base
        library_options = [] if c_library_path is None else ['-H:CLibraryPath=' + str(c_library_path)]
        subprocess.run([str(java_home / ('bin/native-image.cmd' if os.name == 'nt' else 'bin/native-image')), '-J-Xmx4g', '--parallelism=2', *library_options,
                        '--no-fallback', '--exact-reachability-metadata', '-march=compatibility',
                        '-H:ConfigurationFileDirectories=' + str(configuration),
                        '-cp', classpath + os.pathsep + str(compiled), PROBE, '-o', str(output_base)],
                       check=True, timeout=900)
        # The same native executable must reject both a missing companion and
        # a companion symlink, even with a usable Java installation on PATH.
        for linked in (False, True):
            if linked:
                (directory / 'plugin-runner').symlink_to(runner, target_is_directory=True)
            result = subprocess.run([str(binary), '-XX:MissingRegistrationReportingMode=Exit',
                                     str(directory / ('missing-' + str(linked))),
                                     '--reject-incomplete-installation'], capture_output=True,
                                    text=True, timeout=30)
            if result.returncode != 0 or 'PLUGIN_INSTALLATION_REJECTED' not in result.stdout.splitlines():
                raise RuntimeError('Native incomplete installation was not rejected\n' + result.stdout + result.stderr)
        installed_probe = installation / ('.plugin-probe-' + uuid.uuid4().hex + ('.exe' if os.name == 'nt' else ''))
        try:
            shutil.copy2(binary, installed_probe)
            child = subprocess.Popen([str(installed_probe), '-XX:MissingRegistrationReportingMode=Exit',
                                      str(directory / 'work')], stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True)
            try:
                output, _ = child.communicate(timeout=180)
            except subprocess.TimeoutExpired:
                child.terminate()
                try:
                    output, _ = child.communicate(timeout=15)
                except subprocess.TimeoutExpired:
                    child.kill()
                    output, _ = child.communicate()
                raise RuntimeError('Native plugin probe timed out\n' + output) from None
            if child.returncode != 0 or 'PLUGIN_INSTALLATION_OK' not in output.splitlines() or 'PLUGIN_INSTALLATION_V2_OK' not in output.splitlines():
                raise RuntimeError('Native plugin probe failed\n' + output)
            print(output, end='')
        finally:
            installed_probe.unlink(missing_ok=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, required=True)
    target = parser.add_mutually_exclusive_group(required=True)
    target.add_argument('--executable', type=Path)
    target.add_argument('--installation', type=Path, help='Companion directory for standalone native broker acceptance')
    parser.add_argument('--c-library-path', type=Path)
    args = parser.parse_args()
    libraries = None if args.c_library_path is None else args.c_library_path.resolve(strict=True)
    if args.executable is not None:
        verify(args.java_home.resolve(), args.executable, libraries)
    else:
        verify_installation(args.java_home.resolve(), args.installation, libraries)


if __name__ == '__main__':
    main()
