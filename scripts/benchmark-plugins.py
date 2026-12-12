#!/usr/bin/env python3
"""Counterbalanced full-window Java plugin acceptance. Run without other builds or benchmarks."""
import argparse
import csv
import hashlib
import json
import math
import os
from pathlib import Path
import statistics
import subprocess
import tempfile
import time


def percentile(values, fraction=.95):
    if not values or any(not math.isfinite(value) or value < 0 for value in values):
        raise ValueError('Expected finite nonnegative timing samples')
    return sorted(values)[math.ceil(len(values) * fraction) - 1]


def summarize(path):
    metrics = {}
    indices = {}
    with path.open(encoding='utf-8', newline='') as stream:
        for row in csv.DictReader(stream):
            metric, index = row['metric'], int(row['sample'])
            if index in indices.setdefault(metric, set()):
                raise ValueError('Duplicate timing sample')
            indices[metric].add(index)
            metrics.setdefault(metric, []).append(float(row['milliseconds']))
    expected = {'input_to_layout': 100, 'input_fx': 100, 'format_to_layout': 24, 'page_to_layout': 60}
    if set(metrics) != set(expected) or any(indices[name] != set(range(count)) for name, count in expected.items()):
        raise ValueError(f'Incomplete workload: {path.name}')
    return {name: {'count': len(values), 'p95_ms': percentile(values)} for name, values in metrics.items()}


def fingerprint(directories):
    digest = hashlib.sha256()
    for role, directory in sorted(directories.items()):
        if not directory.is_dir():
            raise ValueError(f'Missing benchmark input: {role}')
        for path in sorted(directory.rglob('*')):
            if path.is_file():
                digest.update(role.encode() + b'\0' + str(path.relative_to(directory)).encode() + b'\0')
                digest.update(path.read_bytes())
    return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--java', type=Path, required=True)
    parser.add_argument('--baseline-classes', type=Path, required=True)
    parser.add_argument('--current-classes', type=Path, required=True)
    parser.add_argument('--test-classes', type=Path, required=True)
    parser.add_argument('--sdk-classes', type=Path, required=True)
    parser.add_argument('--runtime-classes', type=Path, required=True)
    parser.add_argument('--classpath-file', type=Path, required=True)
    parser.add_argument('--baseline-revision', required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--pairs', type=int, default=5)
    args = parser.parse_args()
    if args.pairs < 5:
        parser.error('At least five complete counterbalanced pairs are required')
    args.output.mkdir(parents=True, exist_ok=False)
    dependencies = [entry for entry in args.classpath_file.read_text().strip().split(os.pathsep)
                    if not Path(entry).name.startswith(('RichMarkDownEditor-', 'plugin-sdk-', 'plugin-runtime-'))]
    common = [args.test_classes, args.sdk_classes, args.runtime_classes]
    root = Path(__file__).resolve().parent.parent
    baseline = json.loads((args.baseline_classes.parent / 'baseline.json').read_text())
    if baseline['revision'] != args.baseline_revision:
        raise ValueError('Reference classes do not match the declared baseline revision')
    sources = {name: root / name for name in ('editor/src', 'plugin-sdk/src', 'plugin-runtime/src', 'rich-text-area/rta/src/main')}
    compiled = {'baseline': args.baseline_classes, 'editor': args.current_classes,
                'tests': args.test_classes, 'sdk': args.sdk_classes, 'runtime': args.runtime_classes}
    source_hash, compiled_hash = fingerprint(sources), fingerprint(compiled)
    records = []
    metadata = {'baseline_revision': args.baseline_revision, 'current_source_sha256': source_hash,
                'compiled_input_sha256': compiled_hash,
                'pairs': args.pairs, 'started_utc': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                'method': 'Nearest-rank p95 per process; median paired p95 ratio per workload. FX gate uses median paired p95 difference.',
                'runs': records}
    (args.output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')
    comparisons = {mode: {} for mode in ('disabled', 'enabled', 'overload')}
    for pair in range(args.pairs):
        treatments = ['disabled', 'enabled', 'overload']
        offset = pair % 3
        order = ['baseline'] + treatments[offset:] + treatments[:offset]
        if pair % 2:
            order.reverse()
        results = {}
        for mode in order:
            name = f'{pair + 1:02d}-{mode}'
            profile = args.output / (name + '-profile')
            classes = [args.baseline_classes, args.current_classes] if mode == 'baseline' else [args.current_classes]
            classpath = os.pathsep.join(map(str, common + classes + dependencies))
            command = [str(args.java), '-Xms64m', '-Xmx768m', '-XX:MaxDirectMemorySize=128m', '-XX:ActiveProcessorCount=2',
                       '--enable-native-access=ALL-UNNAMED', '-Dprism.order=sw', '-Dglass.platform=Monocle',
                       '-Dmonocle.platform=Headless', '-Dheadless.geometry=1600x1000-32', '-Djava.io.tmpdir=' + tempfile.gettempdir(),
                       f'-Djavafx.cachedir={profile / "javafx-cache"}',
                       f'-Djava.util.prefs.userRoot={profile / "prefs"}', f'-Drme.config.dir={profile / "config"}',
                       '-cp', classpath, 'de.richmarkdown.api.PluginPerformanceMain', mode, str(args.output / (name + '.csv'))]
            print(f'Pair {pair + 1}/{args.pairs}: {mode}', flush=True)
            with (args.output / (name + '.log')).open('w') as log:
                subprocess.run(command, stdout=log, stderr=subprocess.STDOUT, check=True, timeout=90)
            results[mode] = summarize(args.output / (name + '.csv'))
            records.append({'pair': pair + 1, 'mode': mode, 'metrics': results[mode]})
            (args.output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')
        for mode in comparisons:
            for metric in results[mode]:
                before = results['baseline'][metric]['p95_ms']
                after = results[mode][metric]['p95_ms']
                value = after - before if metric == 'input_fx' else after / before
                comparisons[mode].setdefault(metric, []).append(value)
    if source_hash != fingerprint(sources) or compiled_hash != fingerprint(compiled):
        metadata['invalid'] = 'Sources or compiled inputs changed during measurement'
        (args.output / 'metadata.json').write_text(json.dumps(metadata, indent=2) + '\n')
        raise ValueError(metadata['invalid'])
    gates = []
    for mode, metrics in comparisons.items():
        for metric, values in metrics.items():
            limit = .5 if metric == 'input_fx' else (1.03 if mode == 'disabled' else 1.05)
            median = statistics.median(values)
            gates.append({'mode': mode, 'metric': metric, 'paired_values': values, 'median': median,
                          'limit': limit, 'pass': median <= limit})
    report = {'pass': all(gate['pass'] for gate in gates), 'gates': gates}
    (args.output / 'gates.json').write_text(json.dumps(report, indent=2) + '\n')
    print(json.dumps(report, indent=2))
    return 0 if report['pass'] else 1


if __name__ == '__main__':
    raise SystemExit(main())
