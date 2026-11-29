#!/usr/bin/env python3
"""Compile editor and external demos with the installed VS Code ECJ and workspace preferences.

Prepare: mvn -f editor/pom.xml dependency:build-classpath -Dmdep.outputFile=target/diagnostics-classpath.txt
Pass --settings to choose the actual VS Code Java workspace preferences explicitly.
"""
from pathlib import Path
import argparse, json, os, subprocess, sys
root = Path(__file__).resolve().parent.parent
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--settings', type=Path, required=True)
args = parser.parse_args()
plugins = sorted((Path.home()/'.vscode/extensions').glob('redhat.java-*/server/plugins/org.eclipse.jdt.core.compiler.batch_*.jar'))
if not plugins or not args.settings.is_file():
    sys.exit('Installed VS Code ECJ and actual workspace preferences are required.')
java = Path(os.environ['JAVA_HOME'])/'bin/java'
cp = (root/'editor/target/diagnostics-classpath.txt').read_text().strip().split(os.pathsep)
mp = [p for p in cp if not (Path(p).name.startswith('javafx-') and not Path(p).stem.endswith(('-linux','-win','-mac','-mac-aarch64')))]
results = {}
for module in ('editor', 'integration-demos'):
    out = root/module/'target/ecj'; out.mkdir(parents=True, exist_ok=True)
    for kind in ('main', 'test'):
        sources = sorted((root/module/f'src/{kind}/java').rglob('*.java'))
        if not sources: continue
        sourcefile = out/f'{kind}-sources.args'
        sourcefile.write_text('\n'.join('"'+str(p)+'"' for p in sources))
        command = [str(java), '-jar', str(plugins[-1]), '--release', '25', '-encoding', 'UTF-8',
                   '-properties', str(args.settings), '-d', str(out/kind)]
        if kind == 'main':
            paths = mp + ([str(root/'editor/target/ecj/main')] if module != 'editor' else [])
            command += ['--module-path', os.pathsep.join(paths)]
        else:
            command += ['-classpath', os.pathsep.join(cp+[str(out/'main'), str(root/'editor/target/ecj/main')])]
        command += ['@'+str(sourcefile)]
        with (out/f'{kind}.log').open('w') as log:
            results[f'{module}/{kind}'] = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT).returncode
report = root/'editor/target/ecj/result.json'
report.write_text(json.dumps({'compiler':str(plugins[-1]), 'settings':str(args.settings), 'exit_codes':results}, indent=2)+'\n')
print(json.dumps(results)); sys.exit(any(results.values()))
