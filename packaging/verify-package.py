#!/usr/bin/env python3
"""Run the real GUI in an isolated profile and compare native font rendering with its JVM baseline."""
import argparse
import os
import math
import shutil
import signal
from pathlib import Path
import subprocess
import sys
import tempfile


def read_report(path):
    values = {}
    for line in Path(path).read_text(encoding="utf-8").splitlines():
        if line and not line.startswith(("#", "!")) and "=" in line:
            key, value = line.split("=", 1)
            values[key] = value
    return values


def compare(baseline, native):
    if not baseline or baseline.get("sampleCount") != native.get("sampleCount"):
        raise ValueError("Font samples are missing or their counts differ")
    count = int(baseline["sampleCount"])
    if count < 7:
        raise ValueError("Incomplete regular/bold/italic/monospace/heading coverage")
    for key in ("os", "architecture", "outputScaleX", "outputScaleY"):
        expected, actual = baseline.get(key), native.get(key)
        # Both processes run on this same host. GraalVM and HotSpot can report
        # different Windows marketing versions (Server 2022 vs Server 2025).
        # Retain the platform check without treating that label as a metric.
        same_windows = (key == "os" and str(expected).startswith("Windows ")
                        and str(actual).startswith("Windows "))
        if not expected or (expected != actual and not same_windows):
            raise ValueError(f"Baseline and native must use the same environment: {key}")
    for index in range(count):
        prefix = f"sample.{index}."
        if not baseline.get(prefix + "font") or baseline.get(prefix + "font") != native.get(prefix + "font"):
            raise ValueError(f"Different font selected for sample {index}")
        for metric in ("size", "width", "height", "ink.1.0", "ink.1.5", "ink.2.0"):
            key = prefix + metric
            expected, actual = float(baseline[key]), float(native[key])
            # Same OS, same JavaFX version and same renderer: metrics should be
            # effectively identical. Permit minor rasterization differences.
            tolerance = max(2, expected * .08) if metric.startswith("ink.") else .5
            if not math.isfinite(expected) or not math.isfinite(actual) or not expected > 0 or not actual > 0 or abs(expected - actual) > tolerance:
                raise ValueError(f"Native font rendering differs: {key}: JVM={expected}, native={actual}")
    if int(native.get("editorTextLength", "0")) < 40:
        raise ValueError("The actual editor did not load its sample document")


def run_check(command, output, platform, environment=None):
    output = Path(output).resolve()
    output.mkdir(parents=True, exist_ok=True)
    report = output / "fonts.properties"
    report.unlink(missing_ok=True)  # A stale successful report must never pass.
    run_gui([*command, "--verify-package", output], output, platform, environment, "PACKAGE_VERIFICATION_OK ")
    if not report.is_file():
        raise RuntimeError(f"Missing GUI verification report: {report}")
    return read_report(report)


def run_gui(command, output, platform, environment, marker):
    command = list(map(str, command))
    if platform == "linux":
        command = ["xvfb-run", "-a", "--server-args=-screen 0 1600x1200x24"] + command
    log_path = output / "run.log"
    timed_out = False
    # Only Linux wraps Java in xvfb-run and needs a separate process group.
    # Keep macOS GUI processes in the runner's WindowServer login session.
    process_group = os.name != "nt" and platform == "linux"
    with log_path.open("w", encoding="utf-8") as stream:
        process = subprocess.Popen(command, stdout=stream, stderr=subprocess.STDOUT,
                                   env=environment, start_new_session=process_group)
        try:
            code = process.wait(timeout=120)
        except subprocess.TimeoutExpired:
            timed_out = True
            # Kill the complete GUI/display process tree. Killing only xvfb-run
            # leaves Java and Xvfb alive and can make communicate() hang forever.
            if os.name == "nt":
                subprocess.run(["taskkill", "/PID", str(process.pid), "/T", "/F"],
                               stdout=stream, stderr=subprocess.STDOUT, timeout=15, check=False)
            elif process_group:
                os.killpg(process.pid, signal.SIGKILL)
            else:
                process.kill()
            code = process.wait(timeout=15)
    log = log_path.read_text(encoding="utf-8", errors="replace")
    excerpt = log[-4000:]
    for diagnostic in ('MissingReflectionRegistrationError:', 'MissingResourceRegistrationError:',
                       'MissingJNIRegistrationError:'):
        position = log.find(diagnostic)
        if position >= 0:
            excerpt = log[max(0, position - 100):position + 1200] + '\n...\n' + excerpt
            break
    success = any(line.startswith(marker) if marker.endswith(" ") else line == marker
                  for line in log.splitlines())
    if timed_out or code or not success:
        reason = "timeout" if timed_out else str(code)
        raise RuntimeError(f"GUI verification failed ({reason}); full log: {log_path}\n{excerpt}")
    if any(error in log for error in ("MissingReflectionRegistration", "MissingJNIRegistration",
                                     "MissingResourceRegistration", "MissingSerializationRegistration",
                                     "Exception in thread", "UnsatisfiedLinkError", "STARTUP_VERIFICATION_FAILED",
                                     "NoClassDefFoundError", "ExceptionInInitializerError", "MissingResourceException")):
        raise RuntimeError(f"GUI verification reported a runtime error; full log: {log_path}\n{excerpt}")


def run_startup(args, renderer, options):
    """Run the regular main class without application arguments, using only synthetic user data."""
    tracing = args.mode == "trace"
    output = args.output_dir.resolve() / (("startup-jvm-" if tracing else "startup-native-") + renderer)
    output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=output) as temporary:
        profile = Path(temporary)
        settings = profile / "RichMarkDownEditor"
        settings.mkdir()
        document = profile / "startup.md"
        document.write_text("# Grüße aus Köln\n\nMit **Fettdruck** und Umlauten.\n", encoding="utf-8")
        (settings / "settings.properties").write_text("language=de\n", encoding="utf-8")
        (settings / "workspace.properties").write_text(
            f"count=1\nactive=0\n0.path={document.as_posix()}\n", encoding="utf-8")
        env = dict(os.environ, XDG_CONFIG_HOME=temporary, APPDATA=temporary)
        flags = ["-Dmardexas.verify.startup=true", "-Duser.language=de", "-Duser.country=DE",
                 f"-Drme.config.dir={profile}", f"-Djava.util.prefs.userRoot={profile / 'prefs'}",
                 f"-Djavafx.cachedir={profile / 'javafx'}", *options]
        if tracing:
            trace = args.output_dir.resolve() / ("trace-startup-" + renderer)
            if trace.exists():
                shutil.rmtree(trace)
            trace.mkdir()
            command = jvm_command(args, [f"-agentlib:native-image-agent=config-output-dir={trace}", *flags])
        else:
            command = [args.executable.resolve(), "-XX:MissingRegistrationReportingMode=Exit", *flags]
        run_gui(command, output, args.platform, env, "MARDEXAS_STARTUP_OK")
        if read_report(settings / "settings.properties").get("features.acknowledgements.seen") != "true":
            raise RuntimeError(f"First-start settings not persisted, see {output / 'run.log'}")
        if tracing:
            validate_trace(trace)
    print(f"Normal startup, German session, edit/undo/redo and plugin manager passed: {output}")


def jvm_command(args, flags):
    return [args.java, "-Xms64m", "-Xmx768m", "-XX:MaxDirectMemorySize=128m",
            "-XX:ActiveProcessorCount=2", "--enable-native-access=javafx.graphics",
            *flags, "--module-path", args.input_dir.resolve(),
            "--add-exports=com.gluonhq.richtextarea/com.gluonhq.richtextarea.viewmodel=RichMarkDownEditor",
            "--module", "RichMarkDownEditor/de.richmarkdown.Launcher"]


def validate_trace(directory):
    import json
    metadata = json.loads((directory / "reachability-metadata.json").read_text(encoding="utf-8"))
    if not isinstance(metadata, dict) or any(
            not isinstance(metadata.get(key), list) or not metadata[key] for key in ("reflection", "resources")):
        raise ValueError(f"Incomplete Native Image agent trace: {directory}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("mode", choices=("trace", "jvm", "native", "portable", "jar", "flatpak"))
    parser.add_argument("--java", default=str(Path(os.environ.get("JAVA_HOME", "")) / "bin/java"))
    parser.add_argument("--input-dir", type=Path, required=True)
    parser.add_argument("--output-dir", type=Path, required=True)
    parser.add_argument("--platform", choices=("linux", "win", "mac", "mac-aarch64"), required=True)
    parser.add_argument("--executable", type=Path)
    args = parser.parse_args()
    if args.mode in ("native", "trace") and args.platform not in ("linux", "win"):
        parser.error("GraalVM native and trace modes support only linux or win")
    if args.mode == "flatpak" and (args.platform != "linux" or not args.executable):
        parser.error("flatpak requires --platform linux and --executable pointing to its build directory")
    output = args.output_dir.resolve()
    for renderer in ("default", "sw"):
        if args.mode == "flatpak":
            command = ["flatpak", "build", "--runtime", "--socket=x11", "--unset-env=WAYLAND_DISPLAY", "--env=GDK_BACKEND=x11"]
            if renderer == "sw":
                command.append("--env=JAVA_TOOL_OPTIONS=-Dprism.order=sw")
            command.extend([args.executable.resolve(), "/app/bin/mardexas"])
            report = run_check(command, output / ("flatpak-" + renderer), args.platform)
            # Sandbox fonts may differ from the host. Validate completeness and
            # positive finite metrics/pixel counts without comparing font names
            # against an unrelated host font installation.
            compare(report, report)
            continue
        baseline = output / ("jvm-" + renderer)
        trace = output / ("trace-" + renderer)
        if args.mode in ("trace", "jvm"):
            agent = []
            if args.mode == "trace":
                if trace.exists():
                    shutil.rmtree(trace)
                trace.mkdir(parents=True, exist_ok=True)
                agent = [f"-agentlib:native-image-agent=config-output-dir={trace}"]
            options = [] if renderer == "default" else ["-Dprism.order=sw"]
            run_check(jvm_command(args, [*agent, f"-Djavafx.cachedir={baseline / 'javafx'}",
                      "-Dprism.debugfonts=true", *options]), baseline, args.platform)
            if args.mode == "trace":
                validate_trace(trace)
        else:
            if not args.executable:
                parser.error("--executable is required for package verification")
            options = [] if renderer == "default" else ["-Dprism.order=sw"]
            environment = None
            if args.mode == 'native':
                command = [args.executable.resolve(), "-XX:MissingRegistrationReportingMode=Exit",
                           "-Dprism.debugfonts=true", *options]
            elif args.mode == 'jar':
                command = [args.java, '-Dprism.debugfonts=true', *options,
                           '--enable-native-access=ALL-UNNAMED', '-jar', args.executable.resolve()]
            else:
                # jpackage launchers forward command-line -D options to main(),
                # so supply VM options using the VM's supported environment hook.
                environment = dict(os.environ)
                environment['JAVA_TOOL_OPTIONS'] = ' '.join([
                    environment.get('JAVA_TOOL_OPTIONS', ''), '-Dprism.debugfonts=true', *options])
                command = [args.executable.resolve()]
            native = run_check(command, output / (args.mode + "-" + renderer), args.platform, environment)
            compare(read_report(baseline / "fonts.properties"), native)
        if args.mode in ("trace", "native"):
            run_startup(args, renderer, options)
    print(f"Package {args.mode} checks passed: {output}")


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError, KeyError, RuntimeError, subprocess.TimeoutExpired) as error:
        print(error, file=sys.stderr)
        sys.exit(1)
