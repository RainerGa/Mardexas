"""Acceptance analysis must reject partial, duplicated or invalid performance evidence."""
import importlib.util
from pathlib import Path
import tempfile
import unittest

spec = importlib.util.spec_from_file_location('plugin_benchmarks', Path(__file__).with_name('benchmark-plugins.py'))
benchmarks = importlib.util.module_from_spec(spec)
spec.loader.exec_module(benchmarks)


class PluginBenchmarkAnalysisTest(unittest.TestCase):
    def test_nearest_rank_percentile_keeps_outliers_and_rejects_invalid_values(self):
        self.assertEqual(95, benchmarks.percentile(list(range(1, 101))))
        self.assertEqual(1000, benchmarks.percentile([1] * 18 + [1000]))
        for values in ([], [float('nan')], [float('inf')], [-1]):
            with self.subTest(values=values), self.assertRaises(ValueError):
                benchmarks.percentile(values)

    def test_requires_complete_unique_samples_for_every_workload(self):
        rows = ['metric,sample,milliseconds']
        for metric, count in {'input_to_layout': 100, 'input_fx': 100, 'format_to_layout': 24, 'page_to_layout': 60}.items():
            rows.extend(f'{metric},{index},1.5' for index in range(count))
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / 'samples.csv'
            path.write_text('\n'.join(rows))
            self.assertEqual(100, benchmarks.summarize(path)['input_fx']['count'])
            for invalid in (rows[:-1], rows + [rows[-1]], rows[:-1] + ['page_to_layout,59,NaN']):
                path.write_text('\n'.join(invalid))
                with self.assertRaises(ValueError):
                    benchmarks.summarize(path)


if __name__ == '__main__':
    unittest.main()
