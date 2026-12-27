/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginPackages;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/** Windows LPAC and Job Object backend. The native supervisor owns all process handles and ACLs. */
public final class WindowsSandboxLauncher implements SandboxLauncher {
    private final RunnerInstallation installation;
    private final Path supervisor;
    private final Path workDirectory;

    private WindowsSandboxLauncher(RunnerInstallation installation, Path supervisor, Path workDirectory) {
        this.installation = installation; this.supervisor = supervisor; this.workDirectory = workDirectory;
    }

    /** Requires both the native guard DLL and its mandatory native supervisor in this installation. */
    public static WindowsSandboxLauncher fromInstallation(Path workDirectory) throws IOException {
        if (!System.getProperty("os.name").startsWith("Windows")) throw new IOException("Windows sandbox required");
        var guard = RunnerInstallation.current(workDirectory, "mardexas-sandbox.dll");
        var helper = RunnerInstallation.current(workDirectory, "mardexas-sandbox.exe");
        Files.createDirectories(workDirectory);
        return new WindowsSandboxLauncher(guard, helper.guard(), workDirectory.toRealPath());
    }

    @Override public SandboxProcess launch(PluginPackages.Verified plugin) throws IOException {
        Path stage = workDirectory.resolve("runner-" + UUID.randomUUID());
        Files.createDirectory(stage);
        Process started = null;
        try {
            // No installation ACL is broadened. The fresh LPAC SID can read only this private snapshot.
            long[] budget = {0, 0};
            copyTree(installation.javaHome(), stage.resolve("jre"), budget);
            for (int i = 0; i < installation.classpath().size(); i++) {
                copyTree(installation.classpath().get(i), stage.resolve("classpath-" + i), budget);
            }
            Files.copy(installation.guard(), stage.resolve("guard.dll"));
            Files.write(stage.resolve("plugin.jar"), plugin.jar());
            // Native supervisor validates these paths before launching suspended, assigns the job,
            // verifies the token and only then resumes Java. No plugin code runs during preparation.
            var arguments = List.of(supervisor.toString(), "--run", stage.toString(),
                    Long.toString(ProcessHandle.current().pid()), Integer.toString(installation.classpath().size()),
                    plugin.manifest().entryPoint());
            Process process = builder(arguments).start(); started = process;
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!Files.isRegularFile(stage.resolve("ready"), LinkOption.NOFOLLOW_LINKS)) {
                if (!process.isAlive()) {
                    throw new IOException("Windows sandbox startup unconfirmed (supervisor exit 0x"
                            + Integer.toUnsignedString(process.exitValue(), 16) + ")");
                }
                if (System.nanoTime() >= deadline) throw new IOException("Windows sandbox startup timed out");
                try { Thread.sleep(10); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new IOException("Windows sandbox startup interrupted", interrupted);
                }
            }
            return new SandboxProcess() {
                private boolean closed;
                @Override public InputStream input() { return process.getInputStream(); }
                @Override public OutputStream output() { return process.getOutputStream(); }
                @Override public synchronized void close() {
                    if (closed) return;
                    // The independent stop process waits for ActiveProcesses == 0. Killing only
                    // the supervisor would not provide a confirmed process-group termination.
                    try {
                        stop(stage, process);
                        if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Supervisor termination unconfirmed");
                        process.getInputStream().close(); process.getOutputStream().close();
                        remove(stage); closed = true;
                    } catch (IOException failure) { throw new IllegalStateException("Windows sandbox cleanup unconfirmed", failure); }
                    catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt(); throw new IllegalStateException("Windows sandbox cleanup interrupted", interrupted);
                    }
                }
            };
        } catch (IOException | RuntimeException failure) {
            if (started != null) {
                try { stop(stage, started); }
                catch (IOException cleanup) {
                    started.destroyForcibly();
                    cleanup.addSuppressed(failure);
                    throw new SandboxCleanupException("Windows startup cleanup unconfirmed", cleanup);
                }
                try {
                    if (!started.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Windows supervisor termination unconfirmed");
                } catch (IOException cleanup) { throw new SandboxCleanupException("Windows startup cleanup unconfirmed", cleanup); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SandboxCleanupException("Windows startup cleanup interrupted", interrupted);
                }
            }
            remove(stage);
            throw failure;
        }
    }

    private ProcessBuilder builder(List<String> arguments) {
        var builder = new ProcessBuilder(arguments).redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        String systemRoot = System.getenv("SystemRoot");
        if (systemRoot != null) builder.environment().put("SystemRoot", systemRoot);
        return builder;
    }

    private void stop(Path stage, Process runner) throws IOException {
        var process = builder(List.of(supervisor.toString(), "--stop", stage.toString(), Long.toString(runner.pid()))).start();
        try {
            if (!process.waitFor(12, TimeUnit.SECONDS)) throw new IOException("Windows job termination timed out");
            if (process.exitValue() != 0) throw new IOException("Windows job termination unconfirmed (stop exit "
                    + process.exitValue() + ")");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("Windows job termination interrupted", interrupted);
        } finally { process.destroyForcibly(); }
    }

    static byte[] readPolicy(Path file) throws IOException {
        return readPolicyCommand(file);
    }

    /** Null denotes absence confirmed by the protected native system-path lookup. */
    static byte[] readSystemPolicy() throws IOException {
        return readPolicyCommand(null);
    }

    private static byte[] readPolicyCommand(Path file) throws IOException {
        Path temporary = Files.createTempDirectory("mardexas-policy-");
        try {
            var helper = RunnerInstallation.current(temporary, "mardexas-sandbox.exe");
            List<String> command = file == null ? List.of(helper.guard().toString(), "--system-policy")
                    : List.of(helper.guard().toString(), "--policy", file.toAbsolutePath().normalize().toString());
            var process = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try {
                // Read concurrently with the process so a full stdout pipe cannot deadlock the wait.
                var reader = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                    try { return process.getInputStream().readNBytes(65537); }
                    catch (IOException failure) { throw new java.util.concurrent.CompletionException(failure); }
                });
                try {
                    if (!process.waitFor(5, TimeUnit.SECONDS)) throw new IOException("Administrator protected policy required");
                    byte[] bytes = reader.get(1, TimeUnit.SECONDS);
                    if (file == null && process.exitValue() == 4 && bytes.length == 0) return null;
                    if (process.exitValue() != 0) throw new IOException("Administrator protected policy required");
                    if (bytes.length == 0 || bytes.length > 65536) throw new IOException("Invalid policy size");
                    return bytes;
                } finally { reader.cancel(true); }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt(); throw new IOException("Policy verification interrupted", interrupted);
            } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException failure) {
                throw new IOException("Policy verification failed", failure);
            } finally { process.destroyForcibly(); }
        } finally { remove(temporary); }
    }

    private static void copyTree(Path source, Path target, long[] budget) throws IOException {
        try (var walk = Files.walk(source)) {
            for (Path path : walk.toList()) {
                if (++budget[0] > 32768 || source.relativize(path).getNameCount() > 32
                        || Files.isSymbolicLink(path) || Files.readAttributes(path, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isOther()) throw new IOException("Unsupported runner installation tree");
                Path destination = path.equals(source) ? target : target.resolve(source.relativize(path));
                if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(destination);
                else {
                    if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                            || (budget[1] += Files.size(path)) > 768L * 1024 * 1024) throw new IOException("Runner installation budget");
                    Files.copy(path, destination);
                }
            }
        }
    }

    private static void remove(Path stage) throws IOException {
        if (!Files.exists(stage, LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(stage)) {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) deleteAfterExit(path, deadline);
        }
    }

    // Windows may briefly retain a sharing lock after job termination. Bound retries
    // across the entire snapshot and keep the slot reserved on persistent failure.
    static void deleteAfterExit(Path path, long deadline) throws IOException {
        for (;;) {
            try {
                Files.delete(path);
                return;
            } catch (FileSystemException locked) {
                if (System.nanoTime() - deadline >= 0) throw locked;
                try { Thread.sleep(25); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Windows snapshot cleanup interrupted", interrupted);
                }
            }
        }
    }
}
