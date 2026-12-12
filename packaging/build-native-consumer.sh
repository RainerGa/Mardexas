#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to Liberica NIK Full 25.0.4}"
export PATH="$JAVA_HOME/bin:$PATH"
java --list-modules | rg -q '^javafx.graphics@25.0.4$'
output="$PWD/integration-demos/target/native-consumer"
mkdir -p "$output/input" "$output/backend"
python3 - "$output" <<'PY'
from pathlib import Path
import importlib.util, json, os, shutil, sys
out = Path(sys.argv[1])
spec = importlib.util.spec_from_file_location('run_demo', 'packaging/run-demo.py')
demo = importlib.util.module_from_spec(spec)
spec.loader.exec_module(demo)
# Reuse the external consumer's resolved thin-JAR dependencies, including SDK,
# runtime and Gson. JavaFX itself is provided by Liberica NIK Full.
command = demo.command(Path.cwd(), [])
for entry in command[command.index('--module-path') + 1].split(os.pathsep):
    jar = Path(entry)
    if not jar.name.startswith('javafx-'):
        shutil.copy2(jar, out/'input')
# Platform/JDK metadata only. Editor and emoji resources must come from the library JAR.
data = json.loads(Path('packaging/native-image/linux/reachability-metadata.json').read_text())
data['reflection'] = [x for x in data.get('reflection', []) if not x['type'].startswith(('de.richmarkdown.', 'com.gluonhq.'))]
data['resources'] = [x for x in data.get('resources', []) if not str(x.get('glob', x.get('bundle', ''))).startswith(('de/richmarkdown/', 'de.richmarkdown.', 'com/gluonhq/', 'com.gluonhq.'))]
(out/'backend/reachability-metadata.json').write_text(json.dumps(data, indent=2)+'\n')
PY
# GraalVM scans META-INF/native-image on explicit JAR entries, not a directory of modules.
module_path="$(python3 -c 'import os,pathlib,sys; print(os.pathsep.join(map(str,sorted(pathlib.Path(sys.argv[1]).glob("*.jar")))))' "$output/input")"
native-image --module-path "$module_path" \
  --module mardexas.integration.demos/de.richmarkdown.demo.NativeConsumerSmoke \
  --enable-native-access=javafx.graphics --no-fallback -Dprism.order=es2 \
  -H:ConfigurationFileDirectories="$output/backend" -o "$output/consumer"
xvfb-run -a timeout 90 "$output/consumer" -Dprism.forceGPU=true > "$output/run.log" 2>&1
rg -q '^NATIVE_CONSUMER_OK$' "$output/run.log"
echo "Native consumer accepted: $output/run.log"
