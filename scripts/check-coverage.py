"""Verify product coverage using exact JaCoCo counts and matching runtime classes."""

import argparse
from hashlib import sha256
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET


def class_hashes(directory):
    # The JPMS descriptor has no executable code. javac can order its constant
    # pool differently on each platform even for the same module contract.
    descriptor = directory / "module-info.class"
    classes = {file.relative_to(directory): sha256(file.read_bytes()).digest()
               for file in directory.rglob("*.class") if file != descriptor}
    if not classes:
        raise SystemExit(f"No compiled classes in {directory}")
    if descriptor.is_file():
        declaration = subprocess.check_output(["javap", "-p", str(descriptor)])
        if declaration.startswith(b'Compiled from "'):
            declaration = declaration.partition(b"\n")[2]
        classes[Path(descriptor.name)] = sha256(declaration).digest()
    return classes


def validate_sandbox_tests(directory, platform):
    required = {"installedBackendRunsBothSignedContracts"}
    if platform == "windows-2025":
        required.update({
            "windowsDeniesHostFilesLoopbackAndChildProcessesAndTerminatesThreadExhaustion",
            "windowsCleanupWaitsForTransientLocksButRejectsPersistentOnes",
            "windowsPolicyCannotBeEstablishedByUserOwnedFiles",
        })
    else:
        required.update({
            "installationProbeExercisesCurrentRichBinaryAndStoredModelContracts",
            "isolatesFilesystemNetworkAndProcessesAndBrokersAuthorizedEdits",
            "containsMemoryThreadAndTemporaryStorageExhaustionAndReusesOnlyTerminatedSlots",
            "killsHungAndCrashedPluginsAndRejectsOverlap",
        })
    for report in directory.glob("TEST-de.richmarkdown.plugins.runtime.*SandboxTest.xml"):
        for case in ET.parse(report).iter("testcase"):
            if all(case.find(status) is None for status in ("skipped", "failure", "error")):
                required.discard(case.get("name"))
    if required:
        raise SystemExit(f"{platform}: missing successful sandbox tests: {', '.join(sorted(required))}")


def validate_runtime_inputs(directory):
    linux = directory / "ubuntu-24.04"
    windows = directory / "windows-2025"
    if class_hashes(linux / "classes") != class_hashes(windows / "classes"):
        raise SystemExit("Runtime class files differ. Coverage cannot be merged.")
    for platform in (linux, windows):
        data = platform / "jacoco.exec"
        if not data.is_file() or not data.stat().st_size:
            raise SystemExit(f"Missing JaCoCo data in {platform}")
        validate_sandbox_tests(platform / "surefire-reports", platform.name)


def check(name, report, required):
    failed = []
    for metric in ("LINE", "BRANCH"):
        counter = report.find(f"counter[@type='{metric}']")
        if counter is None:
            raise SystemExit(f"{name} has no {metric} counter")
        covered = int(counter.get("covered"))
        total = covered + int(counter.get("missed"))
        print(f"{name} {metric} {covered}/{total} ({100 * covered / total:.2f}%)")
        if metric in required and 10 * covered <= 9 * total:
            failed.append(f"{name} {metric}")
    return failed


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--runtime-inputs", type=Path)
    parser.add_argument("--merged-runtime", type=Path)
    args = parser.parse_args()
    if args.runtime_inputs:
        validate_runtime_inputs(args.runtime_inputs)
        return
    if args.merged_runtime:
        failures = check("plugin-runtime", ET.parse(args.merged_runtime).getroot(), {"LINE"})
    else:
        failures = []
        for module in ("emoji-noto", "rich-text-area/rta", "plugin-sdk", "editor"):
            report = ET.parse(Path(module) / "target/site/jacoco/jacoco.xml").getroot()
            failures.extend(check(module, report, {"LINE"}))
            if module == "editor":
                tables = report.find("package[@name='de/richmarkdown/features/tables']")
                if tables is None:
                    raise SystemExit("Missing table package in editor report")
                failures.extend(check("tables", tables, {"LINE", "BRANCH"}))
    if failures:
        raise SystemExit("Coverage must exceed 90% for " + ", ".join(failures))


if __name__ == "__main__":
    main()
