import importlib.util
from pathlib import Path
import tempfile
import unittest


def load(name):
    spec = importlib.util.spec_from_file_location(name, Path(__file__).with_name(name + '.py'))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


bench = load('benchmark-components')
desktop = load('benchmark-desktop')


class BenchmarkTests(unittest.TestCase):
    def test_monitor_uses_isolated_working_directory(self):
        import sys
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            bench.monitored([sys.executable, '-c',
                             "from pathlib import Path; Path('gc.log').write_text('isolated')"], path, 10)
            self.assertEqual('isolated', (path / 'gc.log').read_text())

    def test_machine_limits_record_host_budget(self):
        limits = bench.machine_limits()
        self.assertGreater(limits['logical_cpus'], 0)
        self.assertGreater(limits['physical_memory_bytes'], 0)

    def test_incomplete_or_duplicate_measurements_fail(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'data.csv'
            for data in ['', 'write,0,1,1,1\n', 'x,0,1,1,1\nx,0,1,1,1\n', 'x,0,1,1,-1\nx,1,1,1,1\n']:
                path.write_text(data)
                with self.assertRaises(ValueError):
                    bench.read_samples(path, 2)
            path.write_text('x,1,8,2,20\nx,0,1,2,40\n')
            summary = bench.read_samples(path, 2)
            self.assertEqual(30, summary['x.allocated_bytes']['median'])
            self.assertEqual(8, summary['x.wall_ns']['p95'])

    def test_long_window_requires_ten_seconds(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'data.csv'
            path.write_text('idle,0,9999999999,0,0\n')
            with self.assertRaises(ValueError):
                bench.read_samples(path, 1, 10_000_000_000)
            path.write_text('idle,0,10000000000,0,0\n')
            self.assertEqual(0, bench.read_samples(path, 1, 10_000_000_000)['idle.cpu_ns']['median'])

    def test_paired_regression_and_inconclusive_results(self):
        def run(value):
            return {'cpu': bench.summary([value])}
        for values, expected in [([106] * 5, 'regression'), ([90] * 4 + [140], 'uncertain'),
                                 ([50] * 5, 'stable_or_better')]:
            report = bench.compare([(run(100), run(v)) for v in values])
            self.assertEqual(expected, report['cpu.median']['status'])
        with self.assertRaises(ValueError):
            bench.compare([(run(0), run(1))])
        absolute = bench.compare([(run(0), run(1))], absolute_metrics=('cpu',))
        self.assertEqual('uncertain', absolute['cpu.median']['status'])
        self.assertIsNone(absolute['cpu.median']['median_ratio'])
        with self.assertRaises(ValueError):
            bench.compare([(run(1), {})])

    def test_desktop_requires_completed_cycles(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder) / 'samples.csv'
            path.write_text('cycle,metric,sample,value,heap_used_bytes\n0,window,0,100,1234\n')
            with self.assertRaises(ValueError):
                desktop.summarize(path.parent, 1, 0)

    def test_startup_only_requires_both_startup_metrics_and_no_workload(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds\n1,100,2\n')
            (path / 'samples.csv').write_text('cycle,metric,sample,value,heap_used_bytes\n'
                                              '0,window,0,100,1234\n0,process_start,0,200,1234\n')
            result = desktop.summarize(path, 1, 0, startup_only=True)
            self.assertEqual(200, result['process_start']['median'])
            with self.assertRaises(ValueError):
                desktop.summarize(path, 1, 0)

    def test_extended_desktop_requires_operations_and_idle_interval(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            counts = dict(window=1, **{'import': 1}, tab=2, input_to_layout=100,
                          input_dispatch=100, dispatch_allocated_bytes=100, undo=1,
                          redo=1, page_view=1, save=1, process_start=1, file_open=1,
                          scroll=100, format=100, search=100)
            (path / 'samples.csv').write_text('cycle,metric,sample,value,heap_used_bytes\n' + ''.join(
                f'0,{metric},{i},100,1234\n' for metric, count in counts.items() for i in range(count)))
            processes = path / 'process.csv'
            processes.write_text('seconds,rss_sum_bytes,cpu_seconds,idle_cycle\n'
                                 '1,100,2,0\n11,110,2.025,0\n12,130,3,\n')
            result = desktop.summarize(path, 1, 0, extended=True)
            self.assertAlmostEqual(.25, result['idle_cpu']['median'])
            self.assertEqual(100, result['file_open']['median'])
            self.assertEqual(130, result['peak_rss_bytes']['median'])
            with self.assertRaises(ValueError):
                desktop.summarize(path, 1, 0, extended=True, search_diagnostics=True)
            with (path / 'samples.csv').open('a') as samples:
                for metric in ('search_dispatch', 'search_cpu', 'search_allocated_bytes'):
                    for i in range(100):
                        samples.write(f'0,{metric},{i},42,1234\n')
            result = desktop.summarize(path, 1, 0, extended=True, search_diagnostics=True)
            self.assertEqual(42, result['search_cpu']['median'])
            with self.assertRaises(ValueError):
                desktop.summarize(path, 1, 0, extended=True)
            processes.write_text('seconds,rss_sum_bytes,cpu_seconds,idle_cycle\n'
                                 '1,100,2,0\n2,110,2.025,0\n')
            with self.assertRaises(ValueError):
                desktop.summarize(path, 1, 0, extended=True)

    def test_search_study_requires_both_scenes_and_exact_timing_breakdown(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds\n1,100,2\n')
            samples = path / 'samples.csv'
            rows = ['cycle,metric,sample,value,heap_used_bytes', '0,window,0,1,1', '0,import,0,1,1']
            values = dict(format=3, scroll=5, dialog_status_layout=10)
            for name in ('search', 'isolated', 'dialog'):
                values[name] = 10 if name == 'dialog' else 7
                for part in ('phase', 'queue', 'setup', 'dispatch', 'cpu', 'allocated_bytes', 'later1',
                             'later2', 'pulse_wait', 'layout', 'busy', 'changes'):
                    values[name + '_' + part] = 1
            rows.extend(f'0,{metric},{index},{value},1' for metric, value in values.items() for index in range(100))
            data = '\n'.join(rows)
            samples.write_text(data)
            result = desktop.summarize(path, 5, 0, search_study=True)
            self.assertEqual(10, result['format_search']['median'])
            self.assertEqual(10, result['dialog']['p99'])
            for side in ('before', 'after'):
                run = path / (side + '-200-1')
                run.mkdir()
                (run / 'samples.csv').write_text(data)
            phases = load('compare-desktop').search_phases(path, 200, 1)
            self.assertEqual(20, phases['after']['isolated']['requested_delay_ms'][12]['n'])
            self.assertEqual(.1, phases['before']['dialog']['pulse_wait_share'])
            for invalid in (data.replace('0,dialog,0,10,1', '0,dialog,0,7,1'),
                            data.replace('0,search_queue,7,1,1', '0,search_queue,7,2,1'),
                            data.replace('0,isolated_phase,3,1,1', '')):
                samples.write_text(invalid)
                with self.assertRaises(ValueError):
                    desktop.summarize(path, 5, 0, search_study=True)

    def test_search_study_targets_require_ten_pairs_and_keep_sizes_separate(self):
        compare = load('compare-desktop')
        row = dict(after=5_500_000, median_ratio=.8, ratios=[.8] * 10, status='stable_or_better')
        rows = {name + '.' + stat: row for name in ('search', 'isolated', 'dialog') for stat in ('median', 'p95')}
        rows['dialog.p95'] = dict(row, after=12_000_001)
        rows['isolated.p95'] = dict(row, ratios=[.8] * 9)
        report = compare.measured_targets({200: rows, 3000: rows})
        self.assertEqual('pass', report[200]['search.median']['status'])
        self.assertEqual('fail', report[3000]['search.median']['status'])
        self.assertEqual('fail', report[200]['dialog.p95']['status'])
        self.assertEqual('unmeasured', report[200]['isolated.p95']['status'])

    def test_navigation_distinguishes_silence_from_a_visible_first_pulse(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds\n1,100,2\n')
            samples = path / 'samples.csv'
            rows = ['cycle,metric,sample,value,heap_used_bytes', '0,window,0,1,1', '0,import,0,1,1']
            values = dict(forced=10, navigation=5, navigation_pulses=1, navigation_scrolls=0)
            for name in ('control', 'direct', 'navigation'):
                for part in ('queue', 'setup', 'dispatch', 'cpu', 'allocated_bytes', 'observed', 'wait', 'layout'):
                    values[name + '_' + part] = int(name != 'control' or part not in ('observed', 'wait', 'layout'))
            rows.extend(f'0,{metric},{index},{value},1' for metric, value in values.items() for index in range(100))
            data = '\n'.join(rows)
            samples.write_text(data)
            result = desktop.summarize(path, 5, 0, navigation_study=True)
            self.assertEqual(0, result['control_observed']['median'])
            self.assertNotIn('control_layout', result)
            self.assertEqual(100, result['navigation_first']['median'])
            self.assertEqual(0, result['navigation_scrolls']['median'])
            compare = load('compare-desktop')
            for side in ('before', 'after'):
                run = path / (side + '-200-1')
                run.mkdir()
                (run / 'samples.csv').write_text(data)
            phases = compare.navigation_phases(path, 200, 1)['after']
            self.assertEqual(0, phases['control_observed'])
            self.assertEqual(100, phases['direct_observed'])
            self.assertEqual(100, phases['navigation_first'])
            self.assertEqual(.2, phases['wait_share'])
            self.assertEqual(20, phases['requested_delay_ms'][12]['n'])
            for invalid in ('navigation_observed,0,1', 'navigation,0,5', 'navigation_pulses,0,1'):
                samples.write_text(data.replace(invalid, invalid[:-1] + '0'))
                with self.assertRaises(ValueError):
                    desktop.summarize(path, 5, 0, navigation_study=True)

    def test_after_format_requires_both_scenes_and_measures_from_search_start(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds\n1,100,2\n')
            rows = ['cycle,metric,sample,value,heap_used_bytes', '0,window,0,1,1', '0,import,0,1,1']
            values = dict(navigation=5, navigation_pulses=1, navigation_scrolls=0, navigation_dirty=0,
                          navigation_format=0, navigation_search=1, navigation_dialog=6,
                          navigation_dialog_pulses=2, navigation_complete=4)
            for part in ('queue', 'setup', 'dispatch', 'cpu', 'allocated_bytes', 'observed', 'wait', 'layout'):
                values['navigation_' + part] = 1
            rows.extend(f'0,{metric},{index},{value},1' for metric, value in values.items() for index in range(100))
            data = '\n'.join(rows)
            samples = path / 'samples.csv'
            samples.write_text(data)
            result = desktop.summarize(path, 5, 0, navigation_study=True, after_format=True)
            self.assertEqual(0, result['navigation_first']['median'])
            self.assertEqual(4, result['navigation_complete']['median'])
            for invalid in ('navigation_dialog_pulses,0,2', 'navigation_complete,0,4', 'navigation_dirty,0,0'):
                samples.write_text(data.replace(invalid, invalid[:-1] + '9' if 'dirty' in invalid else invalid[:-1] + '0'))
                with self.assertRaises(ValueError):
                    desktop.summarize(path, 5, 0, navigation_study=True, after_format=True)

    def test_more_first_pulse_hits_are_an_improvement(self):
        bench = load('benchmark-components')
        for before, after, status in [(90, 100, 'stable_or_better'), (100, 90, 'regression')]:
            pairs = [({'navigation_first': {'median': before}}, {'navigation_first': {'median': after}})] * 5
            row = bench.compare(pairs, statistics_to_compare=('median',),
                                higher_is_better=('navigation_first',))['navigation_first.median']
            self.assertEqual(status, row['status'])
            self.assertEqual(after / before, row['median_ratio'])

    def test_navigation_targets_check_the_worst_run(self):
        compare = load('compare-desktop')
        row = dict(after=1, median_ratio=.6, ratios=[.6] * 10, status='stable_or_better')
        rows = {name: row for name in ('direct_dispatch.median', 'navigation_dispatch.median',
                'navigation.median', 'navigation.p95', 'navigation.p99', 'forced.median', 'forced.p95',
                'navigation_cpu.median', 'navigation_allocated_bytes.median')}
        rows['navigation_first.median'] = dict(row, after=100, worst_after=98)
        rows['navigation_scrolls.median'] = dict(row, after=0, worst_after=1)
        report = compare.measured_targets({200: rows})[200]
        self.assertEqual('fail', report['navigation_first']['status'])
        self.assertEqual('fail', report['navigation_scrolls.median']['status'])
        self.assertEqual('pass', report['navigation_cpu.median']['status'])

    def test_idle_only_separates_host_and_other_processes(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            (path / 'samples.csv').write_text('cycle,metric,sample,value,heap_used_bytes\n'
                                              '0,window,0,100,1234\n0,process_start,0,200,1234\n'
                                              '0,import,0,100,1234\n')
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds,idle_cycle,steady_idle_cycle,'
                                              'host_cpu_seconds,other_cpu_seconds\n'
                                              '1,100,2,0,,1,1\n11,110,3,0,,1.5,1.5\n'
                                              '30,120,4,,0,2,2\n40,130,4.1,,0,2.1,2\n')
            result = desktop.summarize(path, 1, 0, idle_only=True)
            self.assertAlmostEqual(5, result['idle_host_cpu']['median'])
            self.assertAlmostEqual(5, result['idle_other_cpu']['median'])
            self.assertAlmostEqual(1, result['steady_idle_host_cpu']['median'])
            self.assertAlmostEqual(0, result['steady_idle_other_cpu']['median'])

    def test_endurance_growth_uses_heap_and_resident_memory(self):
        with tempfile.TemporaryDirectory() as folder:
            path = Path(folder)
            counts = dict(window=1, **{'import': 1}, tab=2, input_to_layout=100,
                          input_dispatch=100, dispatch_allocated_bytes=100, undo=1,
                          redo=1, page_view=1, save=1, closed=1)
            rows = ['cycle,metric,sample,value,heap_used_bytes\n']
            for cycle in range(2):
                for metric, count in counts.items():
                    value = (cycle + 1) * 3600 * 10**9 if metric == 'closed' else 100
                    rows.extend(f'{cycle},{metric},{i},{value},{100 + 4 * cycle}\n' for i in range(count))
            (path / 'samples.csv').write_text(''.join(rows))
            (path / 'process.csv').write_text('seconds,rss_sum_bytes,cpu_seconds,closed_cycle\n'
                                              '3599,100,2,0\n3600,100,2,0\n'
                                              '7199,108,3,1\n7200,108,3,1\n')
            result = desktop.summarize(path, 1, 7200)
            self.assertAlmostEqual(8, result['closed_growth_2h']['median'])

    def test_targets_distinguish_missed_and_unmeasured_goals(self):
        compare = load('compare-desktop')
        row = dict(before=32_000_000, after=20_000_000, median_ratio=.625,
                   status='stable_or_better')
        report = compare.measured_targets({'200': {'input_to_layout.p95': row},
                                           '3000': {'input_to_layout.p95': row}})
        self.assertEqual('fail', report['200']['input_to_layout']['status'])
        self.assertEqual('pass', report['3000']['input_to_layout']['status'])
        self.assertEqual('unmeasured', report['3000']['pagination']['status'])
        self.assertEqual('unmeasured', report['3000']['closed_growth_8h']['status'])
        startup = dict(row, after=2_000_000_000, median_ratio=.5, ratios=[.5] * 5)
        self.assertEqual('unmeasured', compare.measured_targets({'200': {'process_start.p95': startup}})
                         ['200']['process_start']['status'])
        startup['ratios'] *= 4
        self.assertEqual('pass', compare.measured_targets({'200': {'process_start.p95': startup}})
                         ['200']['process_start']['status'])

    def test_component_resume_keeps_complete_pairs_and_repeats_interrupted_pair(self):
        from unittest.mock import patch
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            probes, before, after = (root / name for name in ('probes', 'before', 'after'))
            for path in (probes, before, after):
                path.mkdir()
            output = root / 'results'
            args = ['benchmark-components.py', '--before', str(before), '--after', str(after),
                    '--probes', str(probes), '--output', str(output), '--case', 'perf.Probe:1']
            calls = []

            def sample(command, directory, timeout):
                calls.append(directory)
                if len(calls) == 4:
                    raise RuntimeError('interrupted')
                (directory / 'samples.csv').write_text(''.join(f'x,{i},1,1,1\n' for i in range(100)))

            with patch.object(bench.subprocess, 'check_output', return_value='JDK'), \
                    patch.object(bench, 'monitored', side_effect=sample), \
                    patch('sys.argv', args):
                with self.assertRaises(RuntimeError):
                    bench.main()
            self.assertEqual(4, len(calls))
            with patch.object(bench.subprocess, 'check_output', return_value='JDK'), \
                    patch.object(bench, 'monitored', side_effect=sample), \
                    patch('sys.argv', args + ['--resume']):
                self.assertEqual(0, bench.main())
            self.assertEqual(12, len(calls))
            preserved = list((output / 'interrupted').iterdir())
            self.assertEqual(1, len(preserved))
            self.assertEqual(2, len(list(preserved[0].iterdir())))
            with patch.object(bench.subprocess, 'check_output', return_value='JDK'), \
                    patch.object(bench, 'machine_limits', return_value={'logical_cpus': 1}), \
                    patch('sys.argv', args + ['--resume']), self.assertRaises(ValueError):
                bench.main()
            (before / 'changed').write_text('new source')
            with patch.object(bench.subprocess, 'check_output', return_value='JDK'), \
                    patch('sys.argv', args + ['--resume']), self.assertRaises(ValueError):
                bench.main()

    def test_paired_desktop_rejects_changed_settings_or_page_count(self):
        from unittest.mock import patch
        compare = load('compare-desktop')
        results = []
        for i in range(10):
            limits = {'physical_memory_bytes': 4 * 1024 ** 3 - (8192 if i >= 8 else 0),
                      'cgroup_v2': [{'memory.max': '4294967296'}]}
            results.append(({'sha256': str(i % 2), 'tabs': 5, 'machine_limits': limits},
                            {'pages': bench.summary([3])}))
        with patch.object(compare, 'load_run', side_effect=results):
            report = compare.paired(Path('examples'), 200, 5)
            self.assertEqual(1, report['pages.median']['median_ratio'])
        limits['physical_memory_bytes'] -= 1024 ** 2
        with patch.object(compare, 'load_run', side_effect=results), self.assertRaises(ValueError):
            compare.paired(Path('examples'), 200, 5)
        limits['physical_memory_bytes'] += 1024 ** 2
        limits['cgroup_v2'][0]['memory.max'] = '4294967295'
        with patch.object(compare, 'load_run', side_effect=results), self.assertRaises(ValueError):
            compare.paired(Path('examples'), 200, 5)
        limits['cgroup_v2'][0]['memory.max'] = '4294967296'
        results[-1][0]['tabs'] = 1
        with patch.object(compare, 'load_run', side_effect=results), self.assertRaises(ValueError):
            compare.paired(Path('examples'), 200, 5)
        results[-1][0]['tabs'] = 5
        results[-1][1]['pages'] = bench.summary([2])
        with patch.object(compare, 'load_run', side_effect=results), self.assertRaises(ValueError):
            compare.paired(Path('examples'), 200, 5)

    def test_desktop_resume_repeats_interrupted_pair_and_checks_profiles(self):
        from unittest.mock import patch
        import json
        compare = load('compare-desktop')
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            profiles = root / 'profiles.json'
            profiles.write_text(json.dumps({'before': ['old'], 'after': ['new']}))
            output = root / 'results'
            args = ['compare-desktop.py', str(output), '--run', str(profiles), '--paragraphs', '200']
            calls = []

            def sample(command, check):
                path = Path(command[-1])
                path.mkdir()
                calls.append(path)
                if len(calls) == 4:
                    (path / 'summary.json').touch()  # A reboot may leave an empty file.
                    raise RuntimeError('interrupted')
                (path / 'summary.json').write_text('{}')

            with patch.object(compare.subprocess, 'run', side_effect=sample), patch('sys.argv', args):
                with self.assertRaises(RuntimeError):
                    compare.main()
            expected = {'metric': {'status': 'stable_or_better'}}
            with patch.object(compare.subprocess, 'run', side_effect=sample), \
                    patch.object(compare, 'load_run') as load_run, \
                    patch.object(compare, 'paired', return_value=expected), \
                    patch('sys.argv', args + ['--resume']):
                self.assertEqual(0, compare.main())
                self.assertEqual(2, load_run.call_count)
            self.assertEqual(12, len(calls))
            self.assertEqual(2, len(list(next((output / 'interrupted').iterdir()).iterdir())))
            profiles.write_text(json.dumps({'before': ['changed'], 'after': ['new']}))
            with patch('sys.argv', args + ['--resume']), self.assertRaises(ValueError):
                compare.main()
