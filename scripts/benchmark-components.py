#!/usr/bin/env python3
"""Alternate two frozen classpaths with the same compiled probes. Requires psutil for process counters."""
import argparse
import csv
import hashlib
import itertools
import json
import math
import os
from pathlib import Path
import platform
import re
import shutil
import statistics
import subprocess
import tempfile
import time


def digest(paths):
    result = hashlib.sha256()
    for i, root in enumerate(paths):
        if not root.exists():
            raise ValueError(f'Missing classpath entry {root}')
        for file in sorted(root.rglob('*')) if root.is_dir() else [root]:
            if file.is_file():
                result.update(f'{i}/{file.relative_to(root)}\0'.encode())
                result.update(hashlib.sha256(file.read_bytes()).digest())
    return result.hexdigest()


def summary(values):
    data = sorted(values)
    if not data or any(not math.isfinite(x) or x < 0 for x in data):
        raise ValueError('Missing or invalid sample')
    return {'n': len(data), 'median': statistics.median(data),
            'p95': data[math.ceil(.95 * len(data)) - 1], 'p99': data[math.ceil(.99 * len(data)) - 1],
            'max': data[-1], 'stddev': statistics.pstdev(data)}


def read_samples(path, count, minimum_wall_ns=0):
    groups = {}
    with path.open(encoding='utf-8') as file:
        for name, index, wall, cpu, allocated in csv.reader(file):
            rows = groups.setdefault(name, {})
            if not name or int(index) in rows:
                raise ValueError(f'Duplicate or unnamed sample in {path}')
            if int(wall) < minimum_wall_ns:
                raise ValueError(f'Sample shorter than the required measurement window in {path}')
            rows[int(index)] = (int(wall), int(cpu), int(allocated))
    if not groups or any(set(rows) != set(range(count)) for rows in groups.values()):
        raise ValueError(f'Incomplete samples in {path}')
    return {f'{name}.{metric}': summary(values)
            for name, rows in groups.items()
            for metric, values in zip(('wall_ns', 'cpu_ns', 'allocated_bytes'), zip(*rows.values()))}


def compare(pairs, absolute_metrics=(), statistics_to_compare=('median', 'p95'), higher_is_better=()):
    keys = pairs[0][0].keys()
    if not keys or any(run.keys() != keys for pair in pairs for run in pair):
        raise ValueError('Workloads differ')
    report = {}
    for key in sorted(keys):
        for statistic in statistics_to_compare:
            ratios = []
            for old, new in pairs:
                before, after = old[key][statistic], new[key][statistic]
                if not before and after:
                    if key in absolute_metrics:
                        ratios.append(None)
                        continue
                    raise ValueError('Zero reference for ' + key)
                ratios.append(after / before if before else 1)
            if None in ratios:
                report[key + '.' + statistic] = {
                    'before': statistics.median(old[key][statistic] for old, _ in pairs),
                    'after': statistics.median(new[key][statistic] for _, new in pairs),
                    'ratios': ratios, 'median_ratio': None, 'bootstrap95': [None, None],
                    'status': 'uncertain'}
                continue
            # Exact enumeration of the bootstrap distribution for five pairs.
            if len(ratios) == 5:
                estimates = sorted(statistics.median(r) for r in itertools.product(ratios, repeat=5))
                interval = [estimates[78], estimates[-79]]
            else:
                import random
                rng = random.Random(42)
                estimates = sorted(statistics.median(rng.choices(ratios, k=len(ratios))) for _ in range(10000))
                interval = [estimates[249], estimates[9749]]
            # Keep the reported ratio after/before, regardless of the desirable direction.
            if key in higher_is_better:
                status = ('regression' if interval[1] < 1 / 1.05 else
                          'uncertain' if interval[0] < 1 / 1.05 else 'stable_or_better')
            else:
                status = ('regression' if interval[0] > 1.05 else
                          'uncertain' if interval[1] > 1.05 else 'stable_or_better')
            report[key + '.' + statistic] = {
                'before': statistics.median(old[key][statistic] for old, _ in pairs),
                'after': statistics.median(new[key][statistic] for _, new in pairs),
                'ratios': ratios, 'median_ratio': statistics.median(ratios), 'bootstrap95': interval,
                'status': status}
    return report


def comparable_metadata(metadata):
    """Keep raw totals in the logs. Kernel page accounting can vary across boots."""
    limits = metadata.get('machine_limits', {})
    if 'physical_memory_bytes' not in limits:
        return metadata
    mib = 1024 ** 2
    rounded = (limits['physical_memory_bytes'] + mib // 2) // mib * mib
    return {**metadata, 'machine_limits': {**limits, 'physical_memory_bytes': rounded}}


def machine_limits():
    """Record stable process and host limits so resumed pairs cannot mix resource budgets."""
    import psutil
    process = psutil.Process()
    try:
        affinity = process.cpu_affinity() if hasattr(process, 'cpu_affinity') else None
    except (psutil.AccessDenied, NotImplementedError):
        affinity = None
    limits = {'logical_cpus': psutil.cpu_count(), 'affinity': affinity,
              'physical_memory_bytes': psutil.virtual_memory().total}
    if platform.system() == 'Linux':
        cgroup = Path('/sys/fs/cgroup')
        try:
            membership = next((line[3:] for line in Path('/proc/self/cgroup').read_text().splitlines()
                               if line.startswith('0::')), None)
        except OSError:
            membership = None
        if membership is not None:
            scope = cgroup / membership.lstrip('/')
            ancestor_limits = []
            for path in (scope, *scope.parents):
                values = {}
                for name in ('cpu.max', 'memory.max', 'memory.swap.max', 'cpuset.cpus.effective'):
                    file = path / name
                    try:
                        values[name] = file.read_text().strip()
                    except OSError:
                        pass
                if values:
                    ancestor_limits.append(values)
                if path == cgroup:
                    break
            limits['cgroup_v2'] = ancestor_limits
    return limits


def java_executable(java):
    executable = shutil.which(java)
    if executable is None:
        raise ValueError(f'Java executable not found: {java}')
    return str(Path(executable).resolve())


def process_group(root, psutil):
    processes = {p.pid: p for p in [root] + root.children(recursive=True)}
    if platform.system() == 'Linux':
        uid = os.getuid()
        base = Path(f'/sys/fs/cgroup/user.slice/user-{uid}.slice/user@{uid}.service/mardexasplugins.slice')
        # systemd starts a service outside the Java process tree. Only include
        # units associated with this run's own waiting systemd-run clients.
        for child in list(processes.values()):
            if child.pid == root.pid or child.name() != 'systemd-run':
                continue
            for arg in child.cmdline():
                if re.fullmatch(r'--unit=mardexas-plugin-[0-9a-f-]{36}\.service', arg):
                    try:
                        for pid in (base / arg[7:] / 'cgroup.procs').read_text().split():
                            processes[int(pid)] = psutil.Process(int(pid))
                    except FileNotFoundError:
                        pass
    return processes.values()


def monitored(command, folder, timeout):
    import psutil
    start = time.monotonic()
    cpu = {}
    with (folder / 'samples.csv').open('wb') as out, (folder / 'stderr.log').open('wb') as err, \
            (folder / 'process.csv').open('w', newline='') as stream:
        writer = csv.writer(stream)
        writer.writerow(['seconds', 'rss_sum_bytes', 'cpu_seconds', 'threads', 'handles', 'read_bytes', 'write_bytes',
                         'processes', 'idle_cycle', 'closed_cycle', 'steady_idle_cycle',
                         'host_cpu_seconds', 'other_cpu_seconds'])
        with subprocess.Popen(command, cwd=folder, stdout=out, stderr=err) as child:
            try:
                root = psutil.Process(child.pid)
                root_identity = (root.pid, root.create_time())
                while child.poll() is None:
                    elapsed = time.monotonic() - start
                    if elapsed > timeout:
                        raise TimeoutError(folder)
                    rss = threads = handles = reads = writes = 0
                    try:
                        processes = process_group(root, psutil)
                        complete = True
                        for process in processes:
                            with process.oneshot():
                                usage = process.cpu_times()
                                cpu[process.pid, process.create_time()] = usage.system + usage.user
                                rss += process.memory_info().rss
                                threads += process.num_threads()
                                try:
                                    handles += process.num_handles() if os.name == 'nt' else process.num_fds()
                                    io = process.io_counters()
                                    reads += io.read_bytes
                                    writes += io.write_bytes
                                except psutil.AccessDenied:
                                    complete = False
                        optional = [handles, reads, writes] if complete else ['', '', '']
                        try:
                            phase, _, cycle = (folder / 'config' / 'phase.flag').read_text(encoding='ascii').partition(':')
                        except FileNotFoundError:
                            phase, cycle = '', ''
                        total_cpu = sum(cpu.values())
                        host_cpu = cpu.get(root_identity, 0)
                        writer.writerow([elapsed, rss, total_cpu, threads, *optional, len(processes),
                                         cycle if phase == 'idle' else '', cycle if phase == 'closed' else '',
                                         cycle if phase == 'steady' else '', host_cpu, total_cpu - host_cpu])
                    except psutil.NoSuchProcess:
                        pass
                    time.sleep(.05)
            finally:
                if child.poll() is None:
                    child.kill()
            if child.returncode:
                raise RuntimeError(f'Failed benchmark, see {folder}/stderr.log')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--before', required=True)
    parser.add_argument('--after', required=True)
    parser.add_argument('--probes', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--case', action='append', required=True, help='fully.qualified.Main:fixtureSize')
    parser.add_argument('--java', default='java')
    parser.add_argument('--pairs', type=int, default=5)
    parser.add_argument('--warmup', type=int, default=30)
    parser.add_argument('--samples', type=int, default=100)
    parser.add_argument('--timeout', type=int, default=300)
    parser.add_argument('--long-window', action='store_true',
                        help='Use one measured window of at least ten seconds per independent JVM')
    parser.add_argument('--resume', action='store_true', help='Resume complete pairs with unchanged inputs and settings')
    args = parser.parse_args()
    if args.pairs < 5:
        parser.error('Require at least five independent pairs')
    if args.long_window:
        if args.samples != 1 or args.warmup != 0:
            parser.error('Long windows require --samples 1 --warmup 0')
    elif args.samples < 100 or args.warmup < 1:
        parser.error('Require 100 samples and one warmup')
    minimum_wall_ns = 10_000_000_000 if args.long_window else 0
    args.output = args.output.resolve()
    args.java = java_executable(args.java)
    args.output.mkdir(parents=True, exist_ok=args.resume)
    paths = [[args.probes.resolve()] + [Path(entry).resolve() for entry in cp.split(os.pathsep)] for cp in (args.before, args.after)]
    hashes = [digest(p) for p in paths]
    flags = ['-Xms64m', '-Xmx768m', '-XX:MaxDirectMemorySize=128m', '-XX:ActiveProcessorCount=2',
             '--enable-native-access=ALL-UNNAMED', f'-Dperf.samples={args.samples}', f'-Dperf.warmup={args.warmup}']
    meta = {'sha256': hashes, 'platform': platform.platform(), 'flags': flags, 'cases': args.case, 'pairs': args.pairs,
            'java': subprocess.check_output([args.java, '-version'], stderr=subprocess.STDOUT, text=True),
            'machine_limits': machine_limits(), 'minimum_wall_ns': minimum_wall_ns}
    metadata_file = args.output / 'metadata.json'
    if metadata_file.exists():
        if comparable_metadata(json.loads(metadata_file.read_text())) != comparable_metadata(meta):
            raise ValueError('Input or settings changed since the interrupted measurement')
    else:
        if any(args.output.iterdir()):
            raise ValueError('Cannot resume a directory without benchmark metadata')
        metadata_file.write_text(json.dumps(meta, indent=2))
    report = {}
    for case in args.case:
        name, size = case.split(':')
        pairs = []
        for pair in range(args.pairs):
            results = {}
            folders = [args.output / f'{name}-{int(size)}-{pair + 1}-{side}'
                       for side in ('before', 'after')]
            if all((folder / 'summary.json').is_file() for folder in folders):
                for side, folder in enumerate(folders):
                    results[side] = read_samples(folder / 'samples.csv', args.samples, minimum_wall_ns)
                    if results[side] != json.loads((folder / 'summary.json').read_text()):
                        raise ValueError(f'Inconsistent summary in {folder}')
                pairs.append((results[0], results[1]))
                continue
            if any(folder.exists() for folder in folders):
                interrupted = args.output / 'interrupted'
                interrupted.mkdir(exist_ok=True)
                preserved = Path(tempfile.mkdtemp(prefix=f'{name}-{size}-{pair + 1}-', dir=interrupted))
                for folder in folders:
                    if folder.exists():
                        folder.rename(preserved / folder.name)
            for side in ([1, 0] if pair % 2 else [0, 1]):
                folder = folders[side]
                folder.mkdir()
                command = [args.java, *flags, '-Xlog:gc:file=gc.log',
                           '-Djavafx.cachedir=' + str(folder / 'cache'),
                           '-Djava.util.prefs.userRoot=' + str(folder / 'prefs'),
                           '-Drme.config.dir=' + str(folder / 'config'),
                           '-cp', os.pathsep.join(map(str, paths[side])), name, size]
                monitored(command, folder, args.timeout)
                results[side] = read_samples(folder / 'samples.csv', args.samples, minimum_wall_ns)
                (folder / 'summary.json').write_text(json.dumps(results[side], indent=2))
            pairs.append((results[0], results[1]))
        absolute_metrics = tuple(key for key in pairs[0][0] if not key.endswith('.wall_ns')) if args.long_window else ()
        report[case] = compare(pairs, absolute_metrics=absolute_metrics)
        print(case, 'complete', flush=True)
    if hashes != [digest(p) for p in paths]:
        raise ValueError('Input changed during measurement')
    (args.output / 'comparison.json').write_text(json.dumps(report, indent=2))
    return int(any(row['status'] != 'stable_or_better' for case in report.values() for row in case.values()))


if __name__ == '__main__':
    raise SystemExit(main())
