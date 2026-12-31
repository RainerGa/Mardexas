/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginRunnerInstallationTest {
    @TempDir Path temporary;

    @Test void windowsStagingCopiesOnlyInstallationFilesAndAccountsAcrossSources() throws Exception {
        Path source = Files.createDirectories(temporary.resolve("installation/bin"));
        Path original = Files.writeString(source.resolve("java.exe"), "launcher");
        Path library = Files.writeString(temporary.resolve("runtime.jar"), "jar");
        Path stage = Files.createDirectory(temporary.resolve("stage"));
        long[] budget = {0, 0};
        WindowsSandboxLauncher.copyTree(source.getParent(), stage.resolve("jre"), budget);
        WindowsSandboxLauncher.copyTree(library, stage.resolve("classpath-0"), budget);
        assertArrayEquals(new long[]{4, 11}, budget);
        Files.writeString(original, "changed");
        assertEquals("launcher", Files.readString(stage.resolve("jre/bin/java.exe")));
        assertEquals("jar", Files.readString(stage.resolve("classpath-0")));
        WindowsSandboxLauncher.remove(stage);
        assertTrue(Files.notExists(stage));
        assertEquals("changed", Files.readString(original));
        assertEquals("jar", Files.readString(library));
        WindowsSandboxLauncher.remove(stage);
    }

    @Test void windowsStagingRejectsExcessiveDepthAndCombinedInstallationBudgets() throws Exception {
        Path source = Files.createDirectory(temporary.resolve("source"));
        Path file = Files.writeString(source.resolve("runtime.jar"), "jar");
        long max = 768L * 1024 * 1024;
        WindowsSandboxLauncher.copyTree(file, temporary.resolve("allowed"), new long[]{32767, max - 3});
        assertThrows(IOException.class, () -> WindowsSandboxLauncher.copyTree(file, temporary.resolve("count"), new long[]{32768, 0}));
        assertThrows(IOException.class, () -> WindowsSandboxLauncher.copyTree(file, temporary.resolve("bytes"), new long[]{0, max - 2}));
        assertTrue(Files.notExists(temporary.resolve("count")));
        assertTrue(Files.notExists(temporary.resolve("bytes")));
        Files.createDirectories(source.resolve("d/".repeat(33)));
        Path stage = temporary.resolve("stage");
        assertThrows(IOException.class, () -> WindowsSandboxLauncher.copyTree(source, stage, new long[2]));
        WindowsSandboxLauncher.remove(stage);
        assertTrue(Files.notExists(stage));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void windowsStagingRejectsLinksAndCleanupNeverTraversesTheirTargets() throws Exception {
        Path external = Files.createDirectory(temporary.resolve("external"));
        Path original = Files.writeString(external.resolve("keep"), "original");
        Path source = Files.createDirectory(temporary.resolve("source"));
        Files.createSymbolicLink(source.resolve("alias"), external);
        Path stage = temporary.resolve("stage");
        assertThrows(IOException.class, () -> WindowsSandboxLauncher.copyTree(source, stage, new long[2]));
        assertTrue(Files.notExists(stage.resolve("alias")));
        Files.createSymbolicLink(stage.resolve("alias"), external);
        WindowsSandboxLauncher.remove(stage);
        assertEquals("original", Files.readString(original));
        assertTrue(Files.notExists(stage));
    }

    @Test void windowsCleanupReportsPersistentFailureAndRestoresInterruptStatus() throws Exception {
        Path directory = Files.createDirectory(temporary.resolve("stage"));
        Path child = Files.writeString(directory.resolve("child"), "keep");
        assertThrows(java.nio.file.FileSystemException.class,
                () -> WindowsSandboxLauncher.deleteAfterExit(directory, System.nanoTime()));
        try {
            Thread.currentThread().interrupt();
            var failure = assertThrows(IOException.class, () -> WindowsSandboxLauncher.deleteAfterExit(
                    directory, System.nanoTime() + TimeUnit.SECONDS.toNanos(3)));
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
        assertEquals("keep", Files.readString(child));
        WindowsSandboxLauncher.remove(directory);
    }

    @Test void windowsSupervisorEnvironmentContainsOnlyTheSystemRootWhenAvailable() {
        var command = List.of("supervisor", "--stop", "stage", "123");
        var builder = WindowsSandboxLauncher.builder(command);
        assertEquals(command, builder.command());
        assertEquals(ProcessBuilder.Redirect.DISCARD, builder.redirectError());
        String root = System.getenv("SystemRoot");
        assertEquals(root == null ? Map.of() : Map.of("SystemRoot", root), builder.environment());
    }

    @Test @DisabledOnOs(OS.WINDOWS)
    void windowsBackendRejectsAnUnsupportedPlatformBeforeStaging() {
        Path work = temporary.resolve("work");
        assertThrows(IOException.class, () -> WindowsSandboxLauncher.fromInstallation(work));
        assertTrue(Files.notExists(work));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void linuxLauncherValidatesInstallationAndBuildsAnIsolatedHostCommand() throws Exception {
        Path javaHome = Path.of(System.getProperty("java.home")).toRealPath();
        Path guard = Files.writeString(temporary.resolve("guard"), "guard");
        Path library = Files.writeString(temporary.resolve("library.jar"), "library");
        Path work = temporary.resolve("work");
        assertThrows(IOException.class, () -> new LinuxSandboxLauncher(temporary, List.of(library), guard, work));
        assertThrows(IOException.class, () -> new LinuxSandboxLauncher(javaHome, List.of(), guard, work));
        assertThrows(IOException.class, () -> new LinuxSandboxLauncher(javaHome, List.of(work), guard, work));
        assertThrows(IOException.class, () -> new LinuxSandboxLauncher(javaHome, List.of(library), work, work));
        assertTrue(Files.notExists(work));
        org.junit.jupiter.api.Assumptions.assumeTrue(FlatpakSandboxHost.current() == null);
        var launcher = new LinuxSandboxLauncher(javaHome, List.of(library), guard, work);
        assertTrue(Files.isDirectory(work));
        assertEquals(library.toString(), launcher.hostPath(library));
        assertTrue(launcher.hostDirectory(work));
        assertFalse(launcher.hostDirectory(library));
        assertEquals("library", launcher.hostRead(library));
        assertThrows(IOException.class, () -> launcher.hostRead(work.resolve("missing")));
        var arguments = List.of("/usr/bin/systemctl", "--user", "show");
        var builder = launcher.hostBuilder(arguments);
        assertEquals(arguments, builder.command());
        assertEquals(ProcessBuilder.Redirect.DISCARD, builder.redirectError());
        assertEquals(Map.of("XDG_RUNTIME_DIR", "/run/user/" + LinuxSandboxLauncher.currentUid(), "PATH", "/usr/bin:/bin"),
                builder.environment());
    }

    @Test @DisabledOnOs(OS.LINUX)
    void linuxBackendRejectsUnsupportedPlatformsBeforeCreatingWorkDirectories() {
        Path work = temporary.resolve("work");
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.fromInstallation(work));
        assertThrows(IOException.class, () -> new LinuxSandboxLauncher(temporary, List.of(temporary), temporary, work));
        assertTrue(Files.notExists(work));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void missingJavaIsRejectedWithoutSearchingTheHostPath() throws Exception {
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(null));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(" "));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome("invalid\u0000path"));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(temporary.toString()));
        Files.createDirectory(temporary.resolve("bin"));
        Files.writeString(temporary.resolve("bin/java"), "not executable");
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(temporary.toString()));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void installedJavaUsesItsCanonicalInstallation() throws Exception {
        Path current = Path.of(System.getProperty("java.home")).toRealPath();
        assertEquals(current, LinuxSandboxLauncher.requireJavaHome(current.resolve(".").toString()));
    }
    @Test @EnabledOnOs(OS.LINUX)
    void nativeRunnerIsResolvedBesideTheRealExecutableAndRejectsIncompleteOrLinkedFiles() throws Exception {
        Path executable = temporary.resolve("Mardexas");
        Files.writeString(executable, "native executable");
        assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
        Path runner = Files.createDirectory(temporary.resolve("plugin-runner"));
        Path javaBin = Files.createDirectories(runner.resolve("java/bin"));
        Path launcher = Files.writeString(javaBin.resolve("java"), "launcher");
        assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
        assertTrue(launcher.toFile().setExecutable(true, true));
        for (String component : java.util.List.of("plugin-sdk", "plugin-runtime", "gson")) {
            assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
            Files.writeString(runner.resolve(component + ".jar"), component);
        }
        var installation = NativeRunnerInstallation.beside(executable);
        assertEquals(javaBin.getParent().toRealPath(), installation.javaHome());
        assertEquals(3, installation.classpath().size());
        assertEquals(List.of(runner.resolve("plugin-sdk.jar").toRealPath(), runner.resolve("plugin-runtime.jar").toRealPath(),
                runner.resolve("gson.jar").toRealPath()), installation.classpath());
        assertThrows(UnsupportedOperationException.class, () -> installation.classpath().clear());
        Path alias = temporary.resolve("launch-alias");
        Files.createSymbolicLink(alias, executable);
        assertEquals(installation, NativeRunnerInstallation.beside(alias));
        Path gson = runner.resolve("gson.jar");
        Files.delete(gson);
        Files.createSymbolicLink(gson, runner.resolve("plugin-sdk.jar"));
        assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
        Files.delete(gson);
        Files.writeString(gson, "gson");
        Files.delete(launcher);
        Files.createSymbolicLink(launcher, Path.of(System.getProperty("java.home"), "bin/java"));
        assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
    }


    @Test @EnabledOnOs(OS.LINUX)
    void nativeCompanionIsResolvedFromTheRunningExecutable() throws Exception {
        var executable = ProcessHandle.current().info().command();
        if (executable.isEmpty()) {
            assertThrows(IOException.class, NativeRunnerInstallation::current);
            return;
        }
        Path launcher = Path.of(executable.orElseThrow()).toRealPath();
        Path companion = launcher.resolveSibling("plugin-runner");
        if (Files.notExists(companion)) {
            var failure = assertThrows(IOException.class, NativeRunnerInstallation::current);
            assertEquals("Native plugin installation directory missing", failure.getMessage());
        } else {
            assertEquals(NativeRunnerInstallation.beside(launcher), NativeRunnerInstallation.current());
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void guardInstallationReusesOnlyVerifiedNativeBytesAndTrustedClasspaths() throws Exception {
        String library = "libmardexas-sandbox.so";
        var installed = RunnerInstallation.current(temporary, library);
        assertEquals(Path.of(System.getProperty("java.home")).toRealPath(), installed.javaHome());
        assertTrue(Files.isRegularFile(installed.guard()));
        assertTrue(installed.guard().startsWith(temporary.resolve("native")));
        var trustedClasses = List.of(PluginRunner.class, de.richmarkdown.plugins.Plugin.class, com.google.gson.Gson.class);
        var locations = new java.util.LinkedHashSet<Path>();
        for (Class<?> type : trustedClasses) {
            locations.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()));
        }
        assertEquals(List.copyOf(locations), installed.classpath());
        assertFalse(installed.classpath().isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> installed.classpath().clear());
        assertEquals(installed, RunnerInstallation.current(temporary, library));
        assertNotNull(LinuxSandboxLauncher.fromInstallation(temporary));
        assertInstanceOf(LinuxSandboxLauncher.class, SandboxLaunchers.fromInstallation(temporary));
        Files.writeString(installed.guard(), "different file");
        assertThrows(IOException.class, () -> RunnerInstallation.current(temporary, library));
        assertThrows(IOException.class, () -> RunnerInstallation.current(temporary, "missing.so"));
        var alias = Files.createDirectory(temporary.resolve("alias"));
        Files.createSymbolicLink(alias.resolve("native"), temporary.resolve("native"));
        assertThrows(IOException.class, () -> RunnerInstallation.current(alias, library));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void runnerRejectsUnspecifiedEntryPointBeforeAnyProcessSetup() {
        assertThrows(SecurityException.class, () -> PluginRunner.main(new String[0]));
        assertThrows(SecurityException.class, () -> PluginRunner.main(new String[]{"one", "two"}));
    }
}
