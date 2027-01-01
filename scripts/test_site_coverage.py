"""Regression checks for the two localized coverage charts."""
from pathlib import Path
import runpy
import tempfile
import unittest

SCRIPT = Path(__file__).with_name("site-coverage.py")
SITE = SCRIPT.parents[1] / "docs"
coverage = runpy.run_path(str(SCRIPT))


class SiteCoverageTest(unittest.TestCase):
    def test_both_languages_use_merged_runtime_and_table_counts(self):
        with tempfile.TemporaryDirectory() as temp:
            reports = Path(temp)
            line = '<counter type="LINE" covered="97" missed="3"/>'
            branch = '<counter type="BRANCH" covered="29" missed="2"/>'
            tables = f'<package name="de/richmarkdown/features/tables">{line}{branch}</package>'
            for module in ("editor", "plugin-sdk", "rich-text-area/rta", "emoji-noto"):
                report = reports / module / "target/site/jacoco/jacoco.xml"
                report.parent.mkdir(parents=True)
                report.write_text(f'<report>{tables if module == "editor" else ""}{line}</report>')
            merged = reports / "runtime.xml"
            merged.write_text('<report><counter type="LINE" covered="91" missed="9"/></report>')
            rates, branches = coverage["measure"](reports, merged)
            for lang, label in (("", "93.55% of branches (29 of 31)"), ("de", "93,55 % der Zweige ab (29 von 31)")):
                html = (SITE / lang / "index.html").read_text(encoding="utf-8")
                result = coverage["render"](html, rates, branches, bool(lang))
                self.assertIn(label, result)
                self.assertEqual(1, result.count("width: 91.00%"))
                self.assertEqual(5, result.count("width: 97.00%"))
                self.assertIn("91,00 %" if lang else "91.00%", result)
                self.assertEqual(result, coverage["render"](result, rates, branches, bool(lang)))
                with self.assertRaises(ValueError):
                    coverage["render"](html.replace('data-coverage="editor"', ""), rates, branches, bool(lang))
            merged.write_text('<report><counter type="LINE" covered="9" missed="1"/></report>')
            with self.assertRaises(ValueError):
                coverage["measure"](reports, merged)
