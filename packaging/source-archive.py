#!/usr/bin/env python3
"""Archive the actual build sources, recursively including initialized submodules.

Unlike git archive HEAD, this includes the working-tree changes used to compile
local packages. Ignored caches, targets, credentials and release outputs stay out.
"""
import argparse
from pathlib import Path
import subprocess
import tarfile


def source_files(repository, *, tracked_only=False):
    repository = Path(repository)
    arguments = ['git', '-C', str(repository), 'ls-files', '-z', '--cached']
    if not tracked_only:
        arguments += ['--others', '--exclude-standard']
    result = subprocess.run(arguments, check=True, capture_output=True)
    indexed = subprocess.run(['git', '-C', str(repository), 'ls-files', '-z', '--stage'],
                             check=True, capture_output=True)
    submodules = set()
    for entry in indexed.stdout.decode('utf-8').split('\0'):
        if entry.startswith('160000 '):
            name = entry.split('\t', 1)[1]
            submodules.add(name)
            if not (repository / name / '.git').exists():
                raise ValueError(f'Uninitialized source submodule: {repository / name}')
    for name in sorted(set(result.stdout.decode('utf-8').split('\0')) - {''}):
        path = repository / name
        if name in submodules:
            for child in source_files(path, tracked_only=tracked_only):
                yield Path(name) / child
        elif path.exists() or path.is_symlink():
            yield Path(name)


def create_archive(repository, destination, *, tracked_only=False):
    repository, destination = Path(repository), Path(destination)
    destination.parent.mkdir(parents=True, exist_ok=True)
    files = list(source_files(repository, tracked_only=tracked_only))
    if not files:
        raise ValueError('No application sources found')
    with tarfile.open(destination, 'w:gz') as archive:
        for relative in files:
            archive.add(repository / relative, arcname=str(Path('Mardexas') / relative), recursive=False)
    return len(files)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('destination', type=Path)
    parser.add_argument('--repository', type=Path, default=Path(__file__).resolve().parent.parent)
    parser.add_argument('--tracked-only', action='store_true',
                        help='Include only tracked paths in the source tree and submodules')
    args = parser.parse_args()
    count = create_archive(args.repository, args.destination, tracked_only=args.tracked_only)
    print(f'Archived {count} source files: {args.destination}')


if __name__ == '__main__':
    main()
