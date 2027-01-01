#!/usr/bin/env python3
"""Render both Pages charts from a single successful Linux/Windows CI run."""
import argparse
import json
from pathlib import Path
import re
import subprocess
import tempfile
import xml.etree.ElementTree as ET


def read_counts(report, kind):
    counter, = report.findall(f"counter[@type='{kind}']")
    covered, missed = (int(counter.attrib[key]) for key in ("covered", "missed"))
    total = covered + missed
    if min(covered, missed) < 0 or not total or 10 * covered <= 9 * total:
        raise ValueError(f"Invalid or insufficient {kind} coverage: {covered}/{total}")
    return f"{100 * covered / total:.2f}", covered, total


def measure(reports, runtime):
    results = {}
    for module in ("editor", "plugin-sdk", "rich-text-area/rta", "emoji-noto", "plugin-runtime"):
        source = runtime if module == "plugin-runtime" else reports / module / "target/site/jacoco/jacoco.xml"
        report = ET.parse(source).getroot()
        results[module] = read_counts(report, "LINE")[0]
        if module == "editor":
            tables, = report.findall("package[@name='de/richmarkdown/features/tables']")
            results["tables"] = read_counts(tables, "LINE")[0]
            branches = read_counts(tables, "BRANCH")
    return results, branches


def render(html, results, branches, german):
    def percent(value):
        return value.replace(".", ",") + " %" if german else value + "%"

    for module, value in results.items():
        pattern = rf'(<dd data-coverage="{re.escape(module)}">[^<]*<span[^>]*><span style="width: )[\d.]+(%"></span></span>\s*<strong>)[^<]*(</strong>)'
        html, count = re.subn(pattern, lambda m: m[1] + value + m[2] + percent(value) + m[3], html)
        if count != 1:
            raise ValueError(f"Expected one chart bar for {module}")
    rate, hits, total = branches
    label = (f"Bei den Tabellen decken die Tests auch {percent(rate)} der Zweige ab ({hits} von {total})."
             if german else f"Table tests also cover {percent(rate)} of branches ({hits} of {total}).")
    html, count = re.subn(r'(<p data-branches="tables">)[^<]*', lambda m: m[1] + label, html)
    if count != 1:
        raise ValueError("Missing or duplicate table branch text")
    return html


def download(repo, destination):
    command = ["gh", "run", "list", "-R", repo, "--workflow", "ci.yml", "--branch", "main",
               "--event", "push", "--status", "success", "--json", "databaseId,headSha", "--limit", "10"]
    runs = json.loads(subprocess.check_output(command))
    for run in runs:
        sha = run["headSha"]
        if subprocess.run(["git", "merge-base", "--is-ancestor", sha, "HEAD"]).returncode:
            continue
        # A docs-only follow-up may reuse the report. Never mix revisions of product sources.
        changed = subprocess.check_output(["git", "diff", "--no-renames", "--name-only", "-z", sha, "HEAD"])
        if any(path and not path.startswith((b"docs/", b"releases/")) and
               not re.fullmatch(rb"(README[^/]*|CONTRIBUTING|CHANGELOG[^/]*)\.md", path)
               for path in changed.split(b"\0")):
            continue
        for artifact, folder in (("test-reports-ubuntu-24.04-java-25", "linux"), ("runtime-coverage", "merged")):
            subprocess.run(["gh", "run", "download", str(run["databaseId"]), "-R", repo,
                            "-n", artifact, "-D", destination / folder], check=True)
        print(f"Coverage from {sha}, CI run {run['databaseId']}")
        return True
    return False


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--github", help="owner/repository")
    source.add_argument("--reports", type=Path, help="extracted Linux report artifact")
    parser.add_argument("--runtime", type=Path, help="merged runtime jacoco.xml")
    parser.add_argument("--site", type=Path, default=Path("docs"))
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        dest = Path(temp)
        if args.github:
            if not download(args.github, dest):
                print("No matching successful CI run yet. Keeping the checked-in coverage snapshot.")
                return
            args.reports = dest / "linux"
            args.runtime = dest / "merged/jacoco.xml"
        elif not args.runtime:
            parser.error("--reports requires --runtime")
        results, branches = measure(args.reports, args.runtime)
        pages = {}
        for lang in ("", "de"):
            page = args.site / lang / "index.html"
            pages[page] = render(page.read_text(encoding="utf-8"), results, branches, lang == "de")
        for page, html in pages.items():
            page.write_text(html, encoding="utf-8")
        print(results, "table branches", branches)


if __name__ == "__main__":
    main()
