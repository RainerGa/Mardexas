#!/usr/bin/env python3
"""Compare completed alternating pairs of workspace runs without mixing fixture sizes."""
import argparse
import csv
import importlib.util
import json
from pathlib import Path
import re
import subprocess
import sys
import tempfile

spec = importlib.util.spec_from_file_location('desktop', Path(__file__).with_name('benchmark-desktop.py'))
desktop = importlib.util.module_from_spec(spec)
spec.loader.exec_module(desktop)


def load_run(folder, paragraphs):
    metadata = json.loads((folder / 'metadata.json').read_text())
    if metadata['paragraphs'] != paragraphs:
        raise ValueError(f'Unexpected document size in {folder}')
    flags = dict(flag.split('=', 1) for flag in metadata['flags'] if flag.startswith('-Dperf.'))
    tabs, duration = int(flags['-Dperf.tabs']), int(flags['-Dperf.seconds'])
    metrics = desktop.summarize(folder, tabs, duration, flags.get('-Dperf.completePages') == 'true',
                                flags.get('-Dperf.extended') == 'true', flags.get('-Dperf.startupOnly') == 'true',
                                flags.get('-Dperf.idleOnly') == 'true', flags.get('-Dperf.searchDiagnostics') == 'true',
                                flags.get('-Dperf.searchStudy') == 'true', flags.get('-Dperf.navigationStudy') == 'true',
                                flags.get('-Dperf.afterFormat') == 'true')
    if metrics != json.loads((folder / 'summary.json').read_text()):
        raise ValueError(f'Inconsistent summary in {folder}')
    log = (folder / 'gc.log').read_text()
    if 'Using ' not in log:
        raise ValueError(f'Missing GC log in {folder}')
    pauses = re.findall(r'Pause [^\n]*? ([0-9.]+)ms$', log, re.MULTILINE)
    metrics['gc_pause_total_ms'] = desktop.bench.summary([sum(map(float, pauses))])
    return metadata, metrics


def paired(root, paragraphs, pairs):
    if pairs < 5:
        raise ValueError('Require at least five complete pairs')
    versions = {}
    measurements = []
    for pair in range(1, pairs + 1):
        results = []
        for side in ('before', 'after'):
            folder = root / f'{side}-{paragraphs}-{pair}'
            metadata, metrics = load_run(folder, paragraphs)
            metadata = desktop.bench.comparable_metadata(metadata)
            if versions.setdefault(side, metadata) != metadata:
                raise ValueError(f'Build or settings changed in {folder}')
            results.append(metrics)
        measurements.append(results)
    before, after = versions.values()
    if {k: v for k, v in before.items() if k != 'sha256'} != {k: v for k, v in after.items() if k != 'sha256'}:
        raise ValueError('Different fixtures or runtime settings')
    if 'pages' in measurements[0][0] and len({run['pages']['median'] for pair in measurements for run in pair}) != 1:
        raise ValueError('Page counts differ')
    metrics = measurements[0][0]
    counters = tuple(key for key in metrics if key.endswith(('_busy', '_changes', '_observed', '_scrolls', '_first', '_pulses')))
    if 'navigation' in metrics:
        counters += ('control_allocated_bytes',)
    statistics = ('median', 'p95', 'p99') if 'dialog' in metrics or 'navigation' in metrics else ('median', 'p95')
    report = desktop.bench.compare(measurements, statistics_to_compare=statistics,
                                 higher_is_better=('navigation_first',),
                                 absolute_metrics=('idle_cpu', 'idle_host_cpu', 'idle_other_cpu',
                                                   'steady_idle_cpu', 'steady_idle_host_cpu', 'steady_idle_other_cpu',
                                                   'closed_growth_2h', 'closed_growth_8h') + counters)
    if 'navigation' in metrics:
        for name, worst in [('navigation_scrolls', max), ('navigation_first', min)]:
            report[name + '.median']['worst_after'] = worst(run[name]['median'] for _, run in measurements)
    return report


def search_phases(root, paragraphs, pairs):
    """Describe validated raw traces. A phase shift alone is not a regression."""
    result = {}
    for side in ('before', 'after'):
        groups = {}
        for pair in range(1, pairs + 1):
            with (root / f'{side}-{paragraphs}-{pair}' / 'samples.csv').open() as stream:
                for row in csv.DictReader(stream):
                    groups.setdefault(row['metric'], []).append(int(row['value']))
        result[side] = {}
        for name in ('search', 'isolated', 'dialog'):
            elapsed = groups[name]
            busy = groups[name + '_busy']
            samples = dict(samples=len(elapsed), busy_samples=sum(bool(n) for n in busy),
                           changes=sum(groups[name + '_changes']),
                           pulse_wait_share=sum(groups[name + '_pulse_wait']) / sum(elapsed),
                           dispatch_share=sum(groups[name + '_dispatch']) / sum(elapsed))
            if name in ('isolated', 'dialog'):
                # The probe restarts its 0/3/6/9/12 ms sequence in each 100-sample run.
                samples['requested_delay_ms'] = {
                    delay: desktop.bench.summary(elapsed[i::5]) for i, delay in enumerate(range(0, 15, 3))}
            result[side][name] = samples
    return result


def navigation_phases(root, paragraphs, pairs):
    """Report observed pulse counts independently of the duration of a quiet action."""
    result = {}
    for side in ('before', 'after'):
        groups = {}
        for pair in range(1, pairs + 1):
            with (root / f'{side}-{paragraphs}-{pair}' / 'samples.csv').open() as stream:
                for row in csv.DictReader(stream):
                    groups.setdefault(row['metric'], []).append(int(row['value']))
        if 'navigation_complete' in groups:
            result[side] = dict(samples=len(groups['navigation_complete']),
                                navigation_first=sum(max(a, b) == 1 for a, b in zip(
                                    groups['navigation_pulses'], groups['navigation_dialog_pulses'])),
                                navigation_scrolls=sum(groups['navigation_scrolls']),
                                dirty=sum(groups['navigation_dirty']),
                                dirty_scrolls=sum(a * b for a, b in zip(groups['navigation_dirty'], groups['navigation_scrolls'])))
            continue
        elapsed = groups['navigation']
        result[side] = dict(
            samples=len(elapsed),
            direct_observed=sum(groups['direct_observed']),
            control_observed=sum(groups['control_observed']),
            navigation_first=sum(n == 1 for n in groups['navigation_pulses']),
            navigation_scrolls=sum(groups['navigation_scrolls']),
            wait_share=sum(groups['navigation_wait']) / sum(elapsed),
            dispatch_share=sum(groups['navigation_dispatch']) / sum(elapsed),
            requested_delay_ms={delay: desktop.bench.summary(elapsed[i::5])
                                for i, delay in enumerate(range(0, 15, 3))})
    return result


def measured_targets(report):
    """Assess the measured workload targets; leave unmeasured requirements open."""
    results = {}
    for size, rows in report.items():
        if int(size) not in (200, 3000):
            continue
        large = int(size) == 3000
        # Absolute limits use the median of the run-level p95s (single value
        # per run for CPU, RSS, save and pagination). Relative goals use the
        # median of the paired ratios.
        targets = {
            'cpu_seconds': (0.50, None),
            'peak_rss_bytes': (0.60 if large else 0.70, (900 if large else 500) * 2**20),
            'dispatch_allocated_bytes': (0.40, 128 * 1024),
            'gc_pause_total_ms': (0.50, None),
            'input_to_layout': (None, (33 if large else 16) * 10**6),
            'tab': (None, 100 * 10**6),
            'undo': (None, 50 * 10**6),
            'save': (None, 1000 * 10**6),
            'pagination': (None, 2000 * 10**6),
            'process_start': (0.60, 3000 * 10**6),
            'file_open': (0.40 if large else 0.50, (3000 if large else 500) * 10**6),
            'idle_cpu': (None, 0.5),
            'closed_growth_2h': (None, 5),
            'closed_growth_8h': (None, 5),
            'scroll': (None, 33 * 10**6),
            'format': (None, 100 * 10**6),
            'search': (None, 150 * 10**6),
        }
        checks = {}
        for metric, (ratio_limit, value_limit) in targets.items():
            row = rows.get(metric + '.p95')
            if row is None:
                checks[metric] = {'status': 'unmeasured'}
                continue
            if metric == 'process_start' and len(row['ratios']) < 20:
                checks[metric] = {'status': 'unmeasured', 'fresh_starts': len(row['ratios'])}
                continue
            ratio, value = row['median_ratio'], row['after']
            passes = ((ratio_limit is None or ratio <= ratio_limit)
                      and (value_limit is None or value <= value_limit))
            if metric == 'idle_cpu':
                passes = value < value_limit
            checks[metric] = {'status': ('pass' if passes else 'fail'), 'ratio': ratio,
                              'ratio_limit': ratio_limit, 'value': value, 'value_limit': value_limit,
                              'comparison_status': row['status']}
        if 'dialog.median' in rows:
            for name in ('search', 'isolated', 'dialog'):
                for stat, ms in [('median', 5 if large else 6), ('p95', 12)]:
                    key = f'{name}.{stat}'
                    row = rows[key]
                    limit = ms * 10**6
                    status = 'pass' if row['after'] <= limit else 'fail'
                    if len(row['ratios']) < 10:
                        status = 'unmeasured'
                    checks[key] = dict(status=status, value=row['after'], value_limit=limit,
                                       pairs=len(row['ratios']), comparison_status=row['status'])
        if 'navigation.median' in rows:
            limits = {'direct_dispatch.median': 750_000 if large else 200_000,
                      'navigation_dispatch.median': 1_500_000 if large else 800_000,
                      'navigation.p95': 20_000_000, 'navigation.p99': 33_000_000,
                      'navigation_scrolls.median': 0, 'forced.median': (5 if large else 6) * 10**6,
                      'forced.p95': 12_000_000}
            if 'navigation_complete.median' in rows:
                limits = {'navigation_search.median': 1_500_000 if large else 800_000,
                          'navigation_complete.p95': 20_000_000, 'navigation_complete.p99': 33_000_000,
                          'navigation_scrolls.median': 0}
            for key, limit in limits.items():
                row = rows[key]
                value = row.get('worst_after', row['after'])
                status = 'pass' if value <= limit else 'fail'
                checks[key] = dict(status=status if len(row['ratios']) >= 10 else 'unmeasured',
                                   value=value, value_limit=limit, pairs=len(row['ratios']))
            row = rows['navigation_first.median']
            value = row['worst_after']
            checks['navigation_first'] = dict(status='unmeasured' if len(row['ratios']) < 10
                                              else 'pass' if value >= 99 else 'fail',
                                              value=value, minimum=99, pairs=len(row['ratios']))
            if 'navigation_complete.median' in rows:
                row = rows['navigation_complete.p95']
                ratio = row['median_ratio']
                checks['navigation_complete.p95_ratio'] = dict(
                    status='unmeasured' if len(row['ratios']) < 10 else 'pass' if ratio <= .90 else 'fail',
                    ratio=ratio, ratio_limit=.90, pairs=len(row['ratios']))
                results[size] = checks
                continue
            for name, limit in [('navigation_cpu.median', .75), ('navigation_allocated_bytes.median', .70)]:
                row = rows[name]
                ratio = row['median_ratio']
                checks[name] = dict(status='unmeasured' if len(row['ratios']) < 10
                                    else 'pass' if ratio <= limit else 'fail',
                                    ratio=ratio, ratio_limit=limit, pairs=len(row['ratios']))
        results[size] = checks
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    parser.add_argument('--pairs', type=int, default=5)
    parser.add_argument('--paragraphs', type=int, nargs='+', default=[200, 3000])
    parser.add_argument('--run', type=Path, help='JSON with before and after argument arrays for benchmark-desktop.py')
    parser.add_argument('--resume', action='store_true', help='Resume complete pairs in an existing measurement directory')
    parser.add_argument('--targets', action='store_true', help='Write target coverage and fail if any measured goal is missed or remains open')
    args = parser.parse_args()
    if args.resume and not args.run:
        parser.error('--resume requires --run')
    if args.run:
        if args.pairs < 5 or any(n < 1 for n in args.paragraphs):
            parser.error('Invalid pair count or document size')
        settings = json.loads(args.run.read_text(encoding='utf-8'))
        args.directory.mkdir(mode=0o700, parents=True, exist_ok=args.resume)
        profiles = args.directory / 'profiles.json'
        if profiles.exists():
            if json.loads(profiles.read_text(encoding='utf-8')) != settings:
                raise ValueError('Benchmark profiles changed since the interrupted measurement')
        else:
            if any(args.directory.iterdir()):
                raise ValueError('Cannot resume a directory without benchmark profiles')
            profiles.write_text(json.dumps(settings, indent=2), encoding='utf-8')
        for pair in range(1, args.pairs + 1):
            order = ('before', 'after') if pair % 2 else ('after', 'before')
            for size in args.paragraphs:
                folders = [args.directory / f'{side}-{size}-{pair}' for side in order]
                summaries = [folder / 'summary.json' for folder in folders]
                if all(summary.is_file() and summary.stat().st_size for summary in summaries):
                    for folder in folders:
                        load_run(folder, size)
                    continue
                if any(folder.exists() for folder in folders):
                    interrupted = args.directory / 'interrupted'
                    interrupted.mkdir(exist_ok=True)
                    preserved = Path(tempfile.mkdtemp(prefix=f'{size}-{pair}-', dir=interrupted))
                    for folder in folders:
                        if folder.exists():
                            folder.rename(preserved / folder.name)
                for side in order:
                    folder = args.directory / f'{side}-{size}-{pair}'
                    print(folder.name, flush=True)
                    subprocess.run([sys.executable, '-B', str(Path(__file__).with_name('benchmark-desktop.py')),
                                    *settings[side], '--paragraphs', str(size), '--output', str(folder)], check=True)
    report = {size: paired(args.directory, size, args.pairs) for size in args.paragraphs}
    (args.directory / 'comparison.json').write_text(json.dumps(report, indent=2))
    phases = {size: search_phases(args.directory, size, args.pairs)
              for size, rows in report.items() if 'dialog.median' in rows}
    if phases:
        (args.directory / 'search-phases.json').write_text(json.dumps(phases, indent=2))
    navigation = {size: navigation_phases(args.directory, size, args.pairs)
                  for size, rows in report.items() if 'navigation.median' in rows}
    if navigation:
        (args.directory / 'navigation-phases.json').write_text(json.dumps(navigation, indent=2))
    failed = any(row['status'] != 'stable_or_better' for case in report.values() for row in case.values())
    if args.targets:
        goals = measured_targets(report)
        (args.directory / 'targets.json').write_text(json.dumps(goals, indent=2))
        failed |= any(row['status'] != 'pass' for case in goals.values() for row in case.values())
    return int(failed)


if __name__ == '__main__':
    raise SystemExit(main())
