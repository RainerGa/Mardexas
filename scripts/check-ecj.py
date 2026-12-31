#!/usr/bin/env python3
"""Compile SDK, runtime, emoji, text model, editor and demos with installed VS Code ECJ and workspace preferences.

Prepare: mvn -f editor/pom.xml dependency:build-classpath -Dmdep.outputFile=target/diagnostics-classpath.txt
Pass --settings to choose the actual VS Code Java workspace preferences explicitly.
"""
from pathlib import Path
import argparse, json, os, re, shutil, subprocess, sys
import xml.etree.ElementTree as ET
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
compiled_main = []
local_modules = ('emoji-noto-', 'plugin-sdk-', 'plugin-runtime-', 'rich-text-area-')
for module, release in (('emoji-noto', '21'), ('plugin-sdk', '25'), ('plugin-runtime', '25'), ('rich-text-area/rta', '21'),
                        ('editor', '25'), ('integration-demos', '25')):
    out = root/module/'target/ecj'; out.mkdir(parents=True, exist_ok=True)
    # Preserve workspace diagnostics, applying this module's actual Java release.
    # ECJ properties otherwise override --release with the workspace's Java 25 levels.
    settings_text = args.settings.read_text()
    for key in ('compliance', 'source', 'codegen.targetPlatform'):
        property_name = 'org.eclipse.jdt.core.compiler.' + key
        settings_text = re.sub(r'^' + re.escape(property_name) + r'=.*$',
                               property_name + '=' + release, settings_text, flags=re.MULTILINE)
    module_settings = out/'compiler.prefs'
    module_settings.write_text(settings_text)
    for kind in ('main', 'test'):
        source_root = 'test/java' if module == 'emoji-noto' and kind == 'test' else f'src/{kind}/java'
        sources = sorted((root/module/source_root).rglob('*.java'))
        if module == 'rich-text-area/rta' and kind == 'test':
            # Match the fork-tests profile: historical tests target other upstream APIs.
            pom = ET.parse(root/module/'pom.xml')
            ns = {'m': 'http://maven.apache.org/POM/4.0.0'}
            includes = [node.text for node in pom.findall(
                ".//m:profile[m:id='fork-tests']//m:testInclude", ns)]
            if not includes:
                sys.exit('Missing rich-text-area fork-tests source selection.')
            test_root = root/module/'src/test/java'
            sources = sorted({source for pattern in includes for source in test_root.glob(pattern)})
        if not sources: continue
        if (out/kind).exists(): shutil.rmtree(out/kind)
        sourcefile = out/f'{kind}-sources.args'
        sourcefile.write_text('\n'.join('"'+str(p)+'"' for p in sources))
        command = [str(java), '-jar', str(plugins[-1]), '--release', release, '-encoding', 'UTF-8',
                   '-properties', str(module_settings), '-d', str(out/kind)]
        if kind == 'main':
            paths = compiled_main + [p for p in mp if not Path(p).name.startswith(local_modules) and not (module == 'integration-demos' and Path(p).name.startswith('RichMarkDownEditor-'))]
            command += ['--module-path', os.pathsep.join(paths)]
        else:
            command += ['-classpath', os.pathsep.join([str(out/'main')] + compiled_main + [p for p in cp if not Path(p).name.startswith(local_modules) and not (module == 'integration-demos' and Path(p).name.startswith('RichMarkDownEditor-'))])]
        command += ['@'+str(sourcefile)]
        with (out/f'{kind}.log').open('w') as log:
            results[f'{module}/{kind}'] = subprocess.run(command, stdout=log, stderr=subprocess.STDOUT).returncode
    compiled_main.insert(0, str(out/'main'))
report = root/'editor/target/ecj/result.json'
report.write_text(json.dumps({'compiler':str(plugins[-1]), 'settings':str(args.settings), 'exit_codes':results}, indent=2)+'\n')
print(json.dumps(results)); sys.exit(any(results.values()))
