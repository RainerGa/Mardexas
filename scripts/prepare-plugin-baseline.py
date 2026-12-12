#!/usr/bin/env python3
"""Compile the pre-plugin editor sources and resources from a Git revision into an isolated directory."""
import argparse
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tarfile


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--revision', required=True)
    parser.add_argument('--javac', type=Path, required=True)
    parser.add_argument('--classpath-file', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    root = Path(__file__).resolve().parent.parent
    revision = subprocess.check_output(['git', 'rev-parse', '--verify', args.revision + '^{commit}'], cwd=root, text=True).strip()
    archive = subprocess.check_output(['git', 'archive', revision, '--', 'editor/src/main'], cwd=root)
    args.output.mkdir(parents=True, exist_ok=False)
    with tarfile.open(fileobj=io.BytesIO(archive)) as source:
        source.extractall(args.output / 'source', filter='data')
    source = args.output / 'source/editor/src/main'
    if (source / 'java/de/richmarkdown/api/EditorPlugins.java').exists():
        raise ValueError('The reference already includes plugins; choose the pre-plugin revision')
    classes = args.output / 'classes'
    shutil.copytree(source / 'resources', classes)
    paths = sorted(path for path in (source / 'java').rglob('*.java') if path.name != 'module-info.java')
    argument_file = args.output / 'sources.args'
    argument_file.write_text('\n'.join('"' + path.as_posix() + '"' for path in paths) + '\n')
    dependencies = [entry for entry in args.classpath_file.read_text().strip().split(os.pathsep)
                    if not Path(entry).name.startswith(('RichMarkDownEditor-', 'plugin-sdk-', 'plugin-runtime-'))]
    subprocess.run([str(args.javac), '--release', '25', '-encoding', 'UTF-8', '-cp', os.pathsep.join(dependencies),
                    '-d', str(classes), '@' + str(argument_file)], check=True)
    (args.output / 'baseline.json').write_text(json.dumps({'revision': revision, 'source_files': len(paths)}, indent=2) + '\n')
    print(classes)


if __name__ == '__main__':
    main()
