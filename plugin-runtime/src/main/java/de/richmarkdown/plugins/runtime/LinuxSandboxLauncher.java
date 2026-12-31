/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginPackages;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Linux cgroup-v2, Bubblewrap and seccomp launcher; every layer is mandatory. */
public final class LinuxSandboxLauncher implements SandboxLauncher {
    private final Path javaHome;
    private final List<Path> runnerClasspath;
    private final Path nativeGuard;
    private final Path workDirectory;
    private final FlatpakSandboxHost flatpak;

    /** Uses this installation's trusted SDK, broker and JSON library, plus its bundled native guard. */
    public static LinuxSandboxLauncher fromInstallation(Path workDirectory) throws IOException {
        if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Linux sandbox required");
        var installation = RunnerInstallation.current(workDirectory, "libmardexas-sandbox.so");
        return new LinuxSandboxLauncher(installation.javaHome(), installation.classpath(), installation.guard(), workDirectory);
    }

    /** A native executable without a separately installed Java runtime cannot run Java plugins. */
    static Path requireJavaHome(String home) throws IOException {
        if (home == null || home.isBlank()) throw new IOException("Plugin Java runtime not installed");
        try {
            Path directory = Path.of(home).toRealPath();
            if (!Files.isExecutable(directory.resolve("bin/java"))) throw new IOException("Plugin Java launcher not installed");
            return directory;
        } catch (java.nio.file.InvalidPathException invalid) {
            throw new IOException("Invalid plugin Java runtime installation", invalid);
        }
    }

    /** All supplied paths are trusted host installation files, never plugin-provided paths. */
    public LinuxSandboxLauncher(Path javaHome, List<Path> runnerClasspath, Path nativeGuard,
            Path workDirectory) throws IOException {
        if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Linux sandbox required");
        this.flatpak = FlatpakSandboxHost.current();
        this.javaHome = javaHome.toRealPath();
        if (!Files.isExecutable(this.javaHome.resolve("bin/java"))) throw new IOException("Plugin Java launcher not installed");
        this.runnerClasspath = new ArrayList<>();
        for (Path entry : runnerClasspath) this.runnerClasspath.add(entry.toRealPath());
        if (this.runnerClasspath.isEmpty()) throw new IOException("Missing trusted runner classpath");
        this.nativeGuard = nativeGuard.toRealPath();
        Files.createDirectories(workDirectory);
        this.workDirectory = workDirectory.toRealPath();
        if (flatpak != null) {
            flatpak.path(this.javaHome); flatpak.path(this.workDirectory); flatpak.path(this.nativeGuard);
            for (Path entry : this.runnerClasspath) flatpak.path(entry);
        }
    }

    @Override
    public SandboxProcess launch(PluginPackages.Verified plugin) throws IOException {
        String managerGroup = managerGroup();
        String unit = "mardexas-plugin-" + UUID.randomUUID() + ".service";
        Process started = null;
        boolean unitEstablished = false;
        Path stage = Files.createTempDirectory(workDirectory, "runner-",
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        try {
            Path security = RunnerSecurityConfiguration.copy(javaHome, stage);
            Path jar = stage.resolve("plugin.jar");
            Files.write(jar, plugin.jar());
            Path limits = Path.of("/sys/fs/cgroup" + managerGroup, "mardexasplugins.slice", unit);
            List<String> command = new ArrayList<>(List.of("/usr/bin/systemd-run", "--user", "--pipe",
                    "--wait", "--collect", "--quiet", "--unit=" + unit, "--slice=mardexasplugins.slice",
                    "--property=MemoryMax=512M", "--property=MemorySwapMax=0", "--property=CPUQuota=20%",
                    // Bound CPU bursts as well as total use; keep interactive host work ahead of callbacks.
                    "--property=CPUQuotaPeriodSec=5ms", "--property=CPUWeight=1",
                    "--property=Nice=19", "--property=LimitNICE=0",
                    "--property=CPUSchedulingPolicy=idle",
                    "--property=TasksMax=64", "--property=KillMode=control-group", "--property=RuntimeMaxSec=infinity",
                    // Leave time for systemd to confirm termination within stopUnit's five-second deadline.
                    "--property=TimeoutStopSec=2s",
                    "--property=LimitCORE=0", "--property=UMask=0077",
                    "/usr/bin/bwrap", "--unshare-all", "--unshare-user", "--unshare-cgroup", "--disable-userns", "--assert-userns-disabled",
                    "--die-with-parent", "--new-session", "--cap-drop", "ALL", "--clearenv",
                    "--setenv", "LANG", "C.UTF-8", "--setenv", "HOME", "/tmp",
                    "--ro-bind", hostPath(javaHome), "/jre", "--ro-bind", "/usr/lib", "/usr/lib",
                    "--symlink", "usr/lib", "/lib", "--symlink", "usr/lib64", "/lib64",
                    "--ro-bind", "/usr/lib64", "/usr/lib64", "--dir", "/etc",
                    "--ro-bind", "/etc/ld.so.cache", "/etc/ld.so.cache",
                    "--proc", "/proc", "--dev", "/dev", "--size", "8388608", "--tmpfs", "/tmp",
                    "--ro-bind", limits.toString(), "/limits", "--dir", "/runner", "--dir", "/plugin",
                    "--ro-bind", hostPath(jar), "/plugin/plugin.jar",
                    "--ro-bind", hostPath(nativeGuard), "/runner/libmardexas-sandbox.so"));
            command.addAll(List.of("--ro-bind", hostPath(security), "/jre/conf/security"));
            var classpath = new ArrayList<String>();
            for (int i = 0; i < runnerClasspath.size(); i++) {
                String destination = "/runner/classpath-" + i;
                command.addAll(List.of("--ro-bind", hostPath(runnerClasspath.get(i)), destination));
                classpath.add(destination);
            }
            command.addAll(List.of("--chdir", "/tmp", "--remount-ro", "/", "/jre/bin/java",
                    "-Xmx64m", "-Xss512k", "-XX:MaxMetaspaceSize=64m", "-XX:MaxDirectMemorySize=16m",
                    "-XX:ReservedCodeCacheSize=32m", "-XX:ActiveProcessorCount=1", "-XX:+UseSerialGC",
                    "-XX:+ExitOnOutOfMemoryError", "-Xlog:disable", "-Xlog:all=warning:stderr", "-XX:-UsePerfData", "-XX:+DisableAttachMechanism",
                    "--enable-native-access=ALL-UNNAMED", "-Dfile.encoding=UTF-8", "-Djava.io.tmpdir=/tmp",
                    "-cp", String.join(":", classpath), PluginRunner.class.getName(), plugin.manifest().entryPoint()));
            var builder = hostBuilder(command);
            Process process = builder.start();
            started = process;
            // Establish the unit before exposing a cancellable handle. Otherwise an early
            // close could stop a nonexistent unit while systemd-run was still creating it.
            long startupDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!hostDirectory(limits)) {
                if (!process.isAlive() || System.nanoTime() >= startupDeadline) throw new IOException("Sandbox unit did not start");
                try { Thread.sleep(10); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new IOException("Sandbox startup interrupted", interrupted);
                }
            }
            unitEstablished = true;
            return new SandboxProcess() {
                private boolean closed;
                @Override public InputStream input() { return process.getInputStream(); }
                @Override public OutputStream output() { return process.getOutputStream(); }
                @Override public synchronized void close() {
                    if (closed) return;
                    closed = true;
                    process.destroyForcibly();
                    stopUnit(unit, limits);
                    try { process.getOutputStream().close(); }
                    catch (IOException failure) { cleanupNotice("Sandbox output pipe close failed after termination"); }
                    try { process.getInputStream().close(); }
                    catch (IOException failure) { cleanupNotice("Sandbox input pipe close failed after termination"); }
                    try { Files.deleteIfExists(jar); RunnerSecurityConfiguration.remove(stage); Files.deleteIfExists(stage); }
                    catch (IOException failure) { cleanupNotice("Sandbox staging files remain after termination"); }
                }
            };
        } catch (IOException | RuntimeException failure) {
            if (started != null) {
                started.destroyForcibly();
                try { stopUnit(unit, Path.of("/sys/fs/cgroup" + managerGroup, "mardexasplugins.slice", unit)); }
                catch (RuntimeException unconfirmed) { throw new SandboxCleanupException("Sandbox cleanup unconfirmed", unconfirmed); }
                if (!unitEstablished) throw new SandboxCleanupException("Sandbox startup termination unconfirmed", failure);
            }
            Files.deleteIfExists(stage.resolve("plugin.jar"));
            RunnerSecurityConfiguration.remove(stage);
            Files.deleteIfExists(stage);
            throw failure;
        }
    }

    private static void cleanupNotice(String message) {
        // Termination has already been confirmed; never log plugin-controlled exception text.
        System.getLogger(LinuxSandboxLauncher.class.getName()).log(System.Logger.Level.DEBUG, message);
    }

    String hostPath(Path path) throws IOException {
        return flatpak == null ? path.toString() : flatpak.path(path);
    }

    ProcessBuilder hostBuilder(List<String> arguments) throws IOException {
        var builder = new ProcessBuilder(flatpak == null ? arguments : flatpak.command(arguments));
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        if (flatpak == null) {
            long uid = currentUid();
            builder.environment().put("XDG_RUNTIME_DIR", "/run/user/" + uid);
            builder.environment().put("PATH", "/usr/bin:/bin");
        } else {
            for (String key : List.of("DBUS_SESSION_BUS_ADDRESS", "XDG_RUNTIME_DIR")) {
                String value = System.getenv(key);
                if (value != null) builder.environment().put(key, value);
            }
        }
        return builder;
    }

    /** Kernel process identity; shared-volume ownership is not the broker's identity. */
    static long currentUid() throws IOException {
        Path root = Path.of("").toAbsolutePath().getRoot();
        if (root == null) throw new IOException("Linux filesystem root required");
        byte[] bytes;
        try (var input = Files.newInputStream(root.resolve("proc/self/status"))) { bytes = input.readNBytes(16385); }
        if (bytes.length > 16384) throw new IOException("Process identity budget");
        for (String line : new String(bytes, java.nio.charset.StandardCharsets.US_ASCII).lines().toList()) {
            if (!line.startsWith("Uid:")) continue;
            String[] fields = line.strip().split("\\s+");
            if (fields.length != 5 || !fields[1].matches("[0-9]{1,10}")
                    || !fields[1].equals(fields[2]) || !fields[1].equals(fields[3]) || !fields[1].equals(fields[4])) {
                throw new IOException("Unsupported process identity");
            }
            return Long.parseLong(fields[1]);
        }
        throw new IOException("Process identity unavailable");
    }

    boolean hostDirectory(Path path) throws IOException {
        if (flatpak == null) return Files.isDirectory(path);
        return hostStatus(List.of("/usr/bin/test", "-d", path.toString())) == 0;
    }

    private int hostStatus(List<String> command) throws IOException {
        var process = hostBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS)) throw new IOException("Flatpak host check timed out");
            return process.exitValue();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("Flatpak host check interrupted", interrupted);
        } finally { process.destroyForcibly(); }
    }

    String hostRead(Path path) throws IOException {
        if (flatpak == null) return Files.readString(path);
        var process = hostBuilder(List.of("/usr/bin/cat", path.toString())).start();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) throw new IOException("Flatpak host state unavailable");
            byte[] bytes = process.getInputStream().readNBytes(4097);
            if (bytes.length > 4096) throw new IOException("Flatpak host state budget");
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("Flatpak host check interrupted", interrupted);
        } finally { process.destroyForcibly(); }
    }

    private String managerGroup() throws IOException {
        var process = hostBuilder(List.of("/usr/bin/systemctl", "--user", "show", "--property=ControlGroup", "--value")).start();
        try {
            if (!process.waitFor(3, TimeUnit.SECONDS) || process.exitValue() != 0) throw new IOException("User cgroup manager unavailable");
            String group = new String(process.getInputStream().readNBytes(4096), java.nio.charset.StandardCharsets.UTF_8).strip();
            if (!group.matches("/user.slice/user-[0-9]+.slice/user@[0-9]+.service")) throw new IOException("Unsupported user cgroup");
            return group;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Sandbox startup interrupted", interrupted);
        } finally { process.destroyForcibly(); }
    }

    private void stopUnit(String unit, Path limits) {
        try {
            // systemctl waits for KillMode=control-group deactivation; --no-block is insufficient.
            var stop = hostBuilder(List.of("/usr/bin/systemctl", "--user", "stop", unit))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                if (!stop.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Sandbox stop timed out");
                if (hostDirectory(limits)) {
                    String events;
                    try { events = hostRead(limits.resolve("cgroup.events")); }
                    catch (java.nio.file.NoSuchFileException collected) {
                        if (hostDirectory(limits)) throw collected;
                        return;
                    }
                    if (!events.lines().anyMatch(line -> line.equals("populated 0"))) {
                        throw new IOException("Sandbox process group still populated");
                    }
                } else if (stop.exitValue() != 0) {
                    // If startup itself failed, the unit may already have been collected.
                    var state = hostBuilder(List.of("/usr/bin/systemctl", "--user", "show", unit,
                            "--property=LoadState", "--value")).redirectError(ProcessBuilder.Redirect.DISCARD).start();
                    try {
                        if (!state.waitFor(3, TimeUnit.SECONDS) || state.exitValue() != 0
                                || !new String(state.getInputStream().readNBytes(128), java.nio.charset.StandardCharsets.UTF_8)
                                        .strip().equals("not-found")) throw new IOException("Sandbox state unconfirmed");
                    } finally { state.destroyForcibly(); }
                }
            } finally { stop.destroyForcibly(); }
        } catch (IOException failure) { throw new IllegalStateException("Sandbox cleanup unconfirmed", failure); }
        catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IllegalStateException("Sandbox cleanup interrupted", interrupted);
        }
    }
}
