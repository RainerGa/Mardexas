#!/usr/bin/env python3
"""Build the Java companion of a Native Image without using a host PATH runtime."""
import argparse
import os
import importlib.util
from pathlib import Path
import shutil
import subprocess
import tempfile

spec = importlib.util.spec_from_file_location('copy_runner', Path(__file__).with_name('copy-plugin-runner.py'))
runner = importlib.util.module_from_spec(spec)
spec.loader.exec_module(runner)


def materialize_legal_notices(java_home):
    """Keep jlink notices intact on destination filesystems without symlink support."""
    root = java_home.resolve(strict=True)
    for notice in sorted((root / 'legal').rglob('*')):
        if notice.is_symlink():
            target = notice.resolve(strict=True)
            if not target.is_relative_to(root) or not target.is_file():
                raise ValueError('Linked runtime notice must reference an internal regular file')
            notice.unlink()
            shutil.copy2(target, notice)


def build(java_home, source, destination):
    if destination.exists() or destination.is_symlink():
        raise ValueError('Native runner destination must not exist')
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix='.plugin-runner-', dir=destination.parent) as temporary:
        staging = Path(temporary) / 'plugin-runner'
        runner.copy_runner(source, staging)
        for component in ('plugin-sdk', 'plugin-runtime', 'gson'):
            next(staging.glob(component + '-*.jar')).rename(staging / (component + '.jar'))
        subprocess.run([str(java_home / 'bin/jlink'), '-J-Xmx512m', '-J-XX:ActiveProcessorCount=2',
                        '--module-path', str(java_home / 'jmods'), '--add-modules', 'java.se,jdk.unsupported',
                        '--bind-services', '--strip-debug', '--no-header-files', '--no-man-pages',
                        '--output', str(staging / 'java')], check=True, timeout=180)
        materialize_legal_notices(staging / 'java')
        launcher = staging / ('java/bin/java.exe' if os.name == 'nt' else 'java/bin/java')
        if not launcher.is_file() or launcher.is_symlink():
            raise ValueError('Linked Java launcher missing')
        subprocess.run([str(launcher), '-Xmx64m', '-XX:ActiveProcessorCount=1', '-version'],
                       check=True, timeout=30)
        shutil.move(str(staging), destination)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java-home', type=Path, required=True)
    parser.add_argument('--input', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    build(args.java_home.resolve(), args.input, args.output)


if __name__ == '__main__':
    main()
