#!/usr/bin/env python3
"""Measure an isolated workspace with optional local test plugin builds."""
import argparse
import csv
import importlib.util
import json
import os
from pathlib import Path
import platform
import statistics
import subprocess
import time

spec = importlib.util.spec_from_file_location('components', Path(__file__).with_name('benchmark-components.py'))
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)


def idle_measurements(processes, cycles, phase, prefix):
    by_cycle = {}
    for process in processes:
        if process.get(phase):
            by_cycle.setdefault(int(process[phase]), []).append(process)
    columns = {prefix + '_cpu': 'cpu_seconds'}
    if processes and 'host_cpu_seconds' in processes[0]:
        columns.update({prefix + '_host_cpu': 'host_cpu_seconds', prefix + '_other_cpu': 'other_cpu_seconds'})
    result = {metric: [] for metric in columns}
    for cycle in cycles:
        samples = by_cycle.get(cycle, [])
        if len(samples) < 2:
            raise ValueError('Missing idle measurements')
        seconds = float(samples[-1]['seconds']) - float(samples[0]['seconds'])
        if seconds < 9:
            raise ValueError('Idle interval too short')
        for metric, column in columns.items():
            cpu = float(samples[-1][column]) - float(samples[0][column])
            if cpu < -1e-6:
                raise ValueError('CPU counter decreased during idle measurement')
            result[metric].append(100 * max(0, cpu) / seconds)
    return result


def summarize(folder, tabs, duration, complete_pages=False, extended=False, startup_only=False, idle_only=False,
              search_diagnostics=False, search_study=False, navigation_study=False, after_format=False):
    groups = {}
    cycles = {}
    expected = dict(window=1, **{'import': 1}, tab=2 * tabs, input_to_layout=100,
                    input_dispatch=100, dispatch_allocated_bytes=100, undo=1, redo=1, page_view=1, save=1)
    if startup_only:
        expected = dict(window=1, process_start=1)
    if duration:
        expected['closed'] = 1
    if complete_pages:
        expected.update(pagination=1, pages=1)
    if extended:
        expected.update(file_open=1, scroll=100, format=100, search=100)
        if search_diagnostics:
            expected.update(search_dispatch=100, search_cpu=100, search_allocated_bytes=100)
    if idle_only:
        expected = dict(window=1, **{'import': 1}, process_start=1)
    if search_study:
        if not extended:
            expected = dict(window=1, **{'import': 1}, scroll=100, format=100)
        expected['dialog_status_layout'] = 100
        for name in ('search', 'isolated', 'dialog'):
            expected[name] = 100
            for part in ('phase', 'queue', 'setup', 'dispatch', 'cpu', 'allocated_bytes', 'later1',
                         'later2', 'pulse_wait', 'layout', 'busy', 'changes'):
                expected[name + '_' + part] = 100
    if navigation_study:
        expected = dict(window=1, **{'import': 1}, forced=100, navigation=100, navigation_scrolls=100, navigation_pulses=100)
        for name in ('control', 'direct', 'navigation'):
            for part in ('queue', 'setup', 'dispatch', 'cpu', 'allocated_bytes', 'observed', 'wait', 'layout'):
                expected[name + '_' + part] = 100
    if after_format:
        expected = {key: value for key, value in expected.items() if not key.startswith(('control_', 'direct_', 'forced'))}
        for part in ('dirty', 'format', 'search', 'dialog', 'dialog_pulses', 'complete'):
            expected['navigation_' + part] = 100
    with (folder / 'samples.csv').open() as stream:
        for row in csv.DictReader(stream):
            cycle = int(row['cycle'])
            metric = row['metric']
            indices = cycles.setdefault(cycle, {}).setdefault(metric, [])
            indices.append(int(row['sample']))
            groups.setdefault(metric, []).append(int(row['value']))
            if metric == 'closed':
                groups.setdefault('closed_heap_bytes', []).append(int(row['heap_used_bytes']))
    if not cycles or set(cycles) != set(range(len(cycles))):
        raise ValueError('Missing cycle')
    for cycle, metrics in cycles.items():
        expected_cycle = dict(expected, process_start=1) if extended and cycle == 0 else expected
        if metrics.keys() != expected_cycle.keys() or any(metrics[key] != list(range(n)) for key, n in expected_cycle.items()):
            raise ValueError('Incomplete desktop measurements')
    if search_study:
        for name in ('search', 'isolated', 'dialog'):
            for index, elapsed in enumerate(groups[name]):
                parts = sum(groups[name + '_' + part][index] for part in
                            ('queue', 'setup', 'dispatch', 'later1', 'later2', 'pulse_wait', 'layout'))
                if name == 'dialog':
                    parts = max(parts, groups['dialog_status_layout'][index])
                if elapsed != parts:
                    raise ValueError('Inconsistent search timing')
        groups['format_search'] = [a + b for a, b in zip(groups['format'], groups['search'])]
    if navigation_study:
        for name in (('navigation',) if after_format else ('control', 'direct', 'navigation')):
            observed = groups[name + '_observed']
            for index, seen in enumerate(observed):
                if seen not in (0, 1) or (name == 'navigation' and not seen):
                    raise ValueError('Invalid natural pulse indicator')
                parts = [groups[name + '_' + part][index] for part in ('queue', 'setup', 'dispatch', 'wait', 'layout')]
                if min(parts) < 0 or (not seen and any(parts[-2:])):
                    raise ValueError('Invalid natural pulse timing')
                if name == 'navigation' and groups[name][index] != sum(parts):
                    raise ValueError('Inconsistent navigation timing')
            groups[name + '_observed'] = [sum(observed)]
            if name != 'navigation':
                # Quiet samples have no layout duration. Preserve their indicators in the raw CSV.
                del groups[name + '_wait'], groups[name + '_layout']
        pulses = groups['navigation_pulses']
        if min(pulses) < 1 or min(groups['navigation_scrolls']) < 0:
            raise ValueError('Invalid navigation counters')
        if after_format:
            for i, pulse in enumerate(pulses):
                dialog = groups['navigation_dialog'][i]
                count = groups['navigation_dialog_pulses'][i]
                start = sum(groups['navigation_' + part][i] for part in ('queue', 'setup', 'format'))
                if (count < 1 or groups['navigation_dirty'][i] not in (0, 1)
                        or dialog < start + groups['navigation_search'][i]
                        or max(dialog, groups['navigation'][i]) - start != groups['navigation_complete'][i]):
                    raise ValueError('Inconsistent format and dialog timing')
                pulses[i] = max(pulse, count)
        groups['navigation_first'] = [sum(n == 1 for n in pulses)]
        groups['navigation_scrolls'] = [sum(groups['navigation_scrolls'])]
    if duration and groups['closed'][-1] < duration * 1e9:
        raise ValueError('Duration not reached')
    if complete_pages and (min(groups['pages']) <= 0 or len(set(groups['pages'])) != 1):
        raise ValueError('Invalid or unstable page count')
    with (folder / 'process.csv').open() as stream:
        processes = list(csv.DictReader(stream))
    groups['peak_rss_bytes'] = [max(int(p['rss_sum_bytes']) for p in processes)]
    groups['cpu_seconds'] = [max(float(p['cpu_seconds']) for p in processes)]
    if extended or idle_only:
        groups.update(idle_measurements(processes, cycles, 'idle_cycle', 'idle'))
    if idle_only:
        groups.update(idle_measurements(processes, cycles, 'steady_idle_cycle', 'steady_idle'))
    if duration:
        rss_by_cycle = {}
        for process in processes:
            if process.get('closed_cycle'):
                rss_by_cycle.setdefault(int(process['closed_cycle']), []).append(int(process['rss_sum_bytes']))
        if set(rss_by_cycle) != set(cycles) or any(len(values) < 2 for values in rss_by_cycle.values()):
            raise ValueError('Missing closed-workspace RSS checkpoints')
        groups['closed_rss_bytes'] = [statistics.median(rss_by_cycle[cycle]) for cycle in sorted(cycles)]
    if duration in (7200, 28800):
        heap = groups['closed_heap_bytes']
        rss = groups['closed_rss_bytes']
        if len(heap) < 2 or not heap[0] or not rss[0]:
            raise ValueError('Missing closed-workspace memory baseline')
        groups[f'closed_growth_{duration // 3600}h'] = [100 * max(0, heap[-1] / heap[0] - 1, rss[-1] / rss[0] - 1)]
    return {key: bench.summary(values) for key, values in groups.items()}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--classpath', required=True, help='Includes compiled DesktopProbe, Probe and editor test classes')
    parser.add_argument('--java', default='java')
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--plugin', nargs=2, type=Path, action='append', metavar=('MANIFEST', 'JAR'), default=[])
    parser.add_argument('--open-panel', nargs=2, action='append', metavar=('PLUGIN_ID', 'COMMAND'), default=[])
    parser.add_argument('--paragraphs', type=int, default=200)
    parser.add_argument('--tabs', type=int, default=5)
    parser.add_argument('--seconds', type=int, default=0, help='Repeat closed workspace cycles for this long')
    parser.add_argument('--headless', action='store_true')
    parser.add_argument('--complete-pages', action='store_true', help='Wait for all pages before switching back')
    parser.add_argument('--after-format', action='store_true', help='Format and search in one FX action during the navigation study')
    parser.add_argument('--navigation-study', action='store_true', help='Observe natural pulses and visible search navigation')
    parser.add_argument('--search-study', action='store_true', help='Trace pulse phases and the real Find All dialog')
    parser.add_argument('--search-diagnostics', action='store_true', help='Measure search execution on the FX thread')
    parser.add_argument('--extended', action='store_true', help='Measure startup, file open, idle, scroll, format and search')
    parser.add_argument('--startup-only', action='store_true', help='Measure a fresh workspace startup without the document workload')
    parser.add_argument('--idle-only', action='store_true', help='Measure post-activation and settled idle process CPU')
    args = parser.parse_args()
    if args.after_format and not args.navigation_study:
        parser.error('--after-format requires --navigation-study')
    if args.navigation_study and (args.search_study or args.search_diagnostics or args.seconds or args.idle_only
                                  or args.startup_only or args.extended or args.complete_pages):
        parser.error('Navigation study requires a standalone workspace workload')
    if args.search_study and (args.search_diagnostics or args.seconds or args.idle_only or args.startup_only
                              or (args.complete_pages and not args.extended)):
        parser.error('Search study includes diagnostics and optionally supports the extended workload')
    if args.search_diagnostics and not args.extended:
        parser.error('--search-diagnostics requires --extended')
    if args.startup_only and (args.plugin or args.open_panel or args.seconds or args.extended or args.complete_pages or args.idle_only):
        parser.error('Startup-only measures the initial workspace before extensions or document workload')
    if args.idle_only and (args.seconds or args.extended or args.complete_pages):
        parser.error('Idle-only measures the isolated idle workload')
    if args.tabs < 1 or args.paragraphs < 1 or args.seconds < 0:
        parser.error('Invalid fixture or duration')
    folder = args.output.resolve()
    folder.mkdir(mode=0o700, parents=True, exist_ok=False)
    args.java = bench.java_executable(args.java)
    classpath = [Path(entry).resolve() for entry in args.classpath.split(os.pathsep)]
    args.plugin = [(manifest.resolve(), jar.resolve()) for manifest, jar in args.plugin]
    files = [p for pair in args.plugin for p in pair]
    inputs = classpath + files
    flags = ['-Xms64m', '-Xmx768m', '-XX:MaxDirectMemorySize=128m', '-XX:ActiveProcessorCount=2',
             '--enable-native-access=ALL-UNNAMED', f'-Dperf.tabs={args.tabs}', f'-Dperf.seconds={args.seconds}']
    if args.headless:
        flags.extend(['-Dprism.order=sw', '-Dglass.platform=Monocle', '-Dmonocle.platform=Headless',
                      '-Dheadless.geometry=1600x1000-32'])
    if args.complete_pages:
        flags.append('-Dperf.completePages=true')
    if args.extended:
        flags.append('-Dperf.extended=true')
    if args.after_format:
        flags.append('-Dperf.afterFormat=true')
    if args.navigation_study:
        flags.append('-Dperf.navigationStudy=true')
    if args.search_study:
        flags.append('-Dperf.searchStudy=true')
    if args.search_diagnostics:
        flags.append('-Dperf.searchDiagnostics=true')
    if args.startup_only:
        flags.append('-Dperf.startupOnly=true')
    if args.idle_only:
        flags.append('-Dperf.idleOnly=true')
    commands = dict(args.open_panel)
    plugin_args = []
    for manifest, jar in args.plugin:
        plugin_id = json.loads(manifest.read_text(encoding='utf-8'))['id']
        plugin_args.extend([str(manifest), str(jar), commands.pop(plugin_id, '')])
    if commands:
        parser.error('Unknown plugin for panel command')
    metadata = dict(sha256=bench.digest(inputs), flags=flags.copy(), platform=platform.platform(), panels=args.open_panel,
                    java=subprocess.check_output([args.java, '-version'], stderr=subprocess.STDOUT, text=True),
                    paragraphs=args.paragraphs, plugins=len(args.plugin), machine_limits=bench.machine_limits())
    (folder / 'metadata.json').write_text(json.dumps(metadata, indent=2))
    command = [args.java, *flags, '-Xlog:gc:file=gc.log', f'-Djavafx.cachedir={folder / "cache"}',
               f'-Djava.util.prefs.userRoot={folder / "prefs"}', f'-Drme.config.dir={folder / "config"}',
               '-cp', os.pathsep.join(map(str, classpath)), 'perf.DesktopProbe', str(args.paragraphs), *plugin_args]
    if args.extended or args.startup_only or args.idle_only:
        command.insert(1, f'-Dperf.launchEpochMillis={time.time_ns() // 1_000_000}')
    bench.monitored(command, folder, args.seconds + 300)
    result = summarize(folder, args.tabs, args.seconds, args.complete_pages, args.extended, args.startup_only, args.idle_only,
                       args.search_diagnostics, args.search_study, args.navigation_study, args.after_format)
    if metadata['sha256'] != bench.digest(inputs):
        raise ValueError('Input changed during measurement')
    (folder / 'summary.json').write_text(json.dumps(result, indent=2))


if __name__ == '__main__':
    main()
