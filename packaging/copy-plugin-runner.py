#!/usr/bin/env python3
"""Retain the exact trusted runner JARs beside a linked application runtime."""
import argparse
from pathlib import Path
import shutil


def copy_runner(source, destination):
    jars = []
    for component in ('plugin-sdk', 'plugin-runtime', 'gson'):
        matches = list(source.glob(component + '-*.jar'))
        if len(matches) != 1 or not matches[0].is_file() or matches[0].is_symlink():
            raise ValueError(f'Expected one regular {component} runner JAR')
        jars.append(matches[0])
    destination.mkdir(parents=True, exist_ok=True)
    if any(destination.iterdir()):
        raise ValueError('Runner destination must be empty')
    for jar in jars:
        shutil.copy2(jar, destination / jar.name)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--input', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    copy_runner(args.input, args.output)


if __name__ == '__main__':
    main()
