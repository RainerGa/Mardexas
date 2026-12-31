/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.LINUX)
class FlatpakSandboxHostTest {
    private static final String INFO = "[Application]\nname=io.github.rainerga.Mardexas\n[Instance]\n"
            + "app-path=/var/lib/flatpak/app/files\nruntime-path=/var/lib/flatpak/runtime/files\n";
    @Test void hostIdentityComesFromTheProcessRatherThanSharedVolumeOwnership() throws Exception {
        var identity = new ProcessBuilder("/usr/bin/id", "-u").start();
        try {
            assertTrue(identity.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, identity.exitValue());
            long expected = Long.parseLong(new String(identity.getInputStream().readNBytes(32),
                    java.nio.charset.StandardCharsets.US_ASCII).strip());
            assertEquals(expected, LinuxSandboxLauncher.currentUid());
        } finally { identity.destroyForcibly(); }
    }

    @Test void mapsOnlyDeploymentAndPersistentHostFilesWithComponentBoundaries() throws Exception {
        var host = FlatpakSandboxHost.parse(INFO, Path.of("/home/editor"), 1000);
        assertEquals("/var/lib/flatpak/app/files/opt/mardexas/runtime", host.path(Path.of("/app/opt/mardexas/runtime")));
        assertEquals("/var/lib/flatpak/runtime/files/lib/jvm", host.path(Path.of("/usr/lib/jvm")));
        assertEquals("/home/editor/.var/app/runtime/plugin.jar", host.path(Path.of("/home/editor/.var/app/runtime/plugin.jar")));
        for (String path : List.of("/tmp/plugin.jar", "/application/file", "/home/editor-other/plugin.jar", "/run/user/1000/bus")) {
            assertThrows(IOException.class, () -> host.path(Path.of(path)));
        }
        assertEquals(List.of("/usr/bin/flatpak-spawn", "--host", "--watch-bus", "--clear-env",
                "--env=XDG_RUNTIME_DIR=/run/user/1000", "--env=PATH=/usr/bin:/bin", "/usr/bin/systemctl", "--user", "stop", "unit"),
                host.command(List.of("/usr/bin/systemctl", "--user", "stop", "unit")));
    }
    @Test void rejectsMissingAmbiguousRelativeAndEscapingDeploymentMetadata() {
        for (String value : List.of("", "[Instance]\napp-path=/app\n", INFO + "app-path=/other\n",
                INFO.replace("/var/lib/flatpak/app/files", "relative"), INFO.replace("/var/lib/flatpak/app/files", "/var/../app"),
                INFO.replace("/var/lib/flatpak/app/files", "/var/\\\\app"))) {
            assertThrows(IOException.class, () -> FlatpakSandboxHost.parse(value, Path.of("/home/editor"), 1000));
        }
    }

    @Test void rejectsInvalidHostIdentityAndControlCharactersInDeploymentPaths() {
        Path home = Path.of("/home/editor");
        assertThrows(IOException.class, () -> FlatpakSandboxHost.parse(INFO, home, -1));
        assertThrows(IOException.class, () -> FlatpakSandboxHost.parse(INFO, Path.of("editor"), 1000));
        for (String invalid : List.of("", "/var/flatpak\tapp", "/var/flatpak\u0000app")) {
            String metadata = INFO.replace("/var/lib/flatpak/runtime/files", invalid);
            assertThrows(IOException.class, () -> FlatpakSandboxHost.parse(metadata, home, 1000));
        }
    }

    @Test void mapsNormalizedPathsOnlyWithinTheSelectedDeployment() throws Exception {
        var host = FlatpakSandboxHost.parse(INFO, Path.of("/home/editor"), 1000);
        assertEquals("/var/lib/flatpak/app/files", host.path(Path.of("/app")));
        assertEquals("/var/lib/flatpak/runtime/files/lib", host.path(Path.of("/usr/bin/../lib")));
        assertThrows(IOException.class, () -> host.path(Path.of("/app/../tmp/file")));
        assertThrows(IOException.class, () -> host.path(Path.of("/home/editor/../other/file")));
        var command = host.command(List.of("/usr/bin/test", "-d", "/usr"));
        assertThrows(UnsupportedOperationException.class, command::clear);
    }

    @Test @EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
    void installedFlatpakReadsTheProtectedHostPolicyThroughTheBridge() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(Path.of("/.flatpak-info")));
        var host = FlatpakSandboxHost.current();
        assertNotNull(host);
        byte[] policy = host.readSystemPolicy();
        var expected = policy == null ? null : PluginPolicyFiles.parseDesktop(policy);
        assertEquals(expected, PluginPolicyFiles.readOptionalSystem());
    }

    @Test @EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
    void installedFlatpakUsesHostPathsAndBoundsHostStateReads() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.exists(Path.of("/.flatpak-info")));
        var host = FlatpakSandboxHost.current();
        assertNotNull(host);
        Path cache = Path.of(System.getenv("XDG_CACHE_HOME")).toRealPath();
        Path work = Files.createTempDirectory(cache, ".sandbox-host-test-");
        Path state = work.resolve("state");
        try {
            var installation = RunnerInstallation.current(work, "libmardexas-sandbox.so");
            var launcher = new LinuxSandboxLauncher(installation.javaHome(), installation.classpath(),
                    installation.guard(), work);
            assertEquals(host.path(installation.javaHome()), launcher.hostPath(installation.javaHome()));
            assertEquals(host.path(installation.guard()), launcher.hostPath(installation.guard()));
            for (Path entry : installation.classpath()) {
                assertEquals(host.path(entry), launcher.hostPath(entry));
            }
            var arguments = List.of("/usr/bin/test", "-d", host.path(work));
            var builder = launcher.hostBuilder(arguments);
            assertEquals(host.command(arguments), builder.command());
            var environment = new java.util.HashMap<String, String>();
            for (String key : List.of("DBUS_SESSION_BUS_ADDRESS", "XDG_RUNTIME_DIR")) {
                if (System.getenv(key) != null) environment.put(key, System.getenv(key));
            }
            assertEquals(environment, builder.environment());
            assertTrue(launcher.hostDirectory(Path.of(host.path(work))));
            assertFalse(launcher.hostDirectory(state));
            assertThrows(IOException.class, () -> launcher.hostRead(state));
            String limit = "x".repeat(4096);
            Files.writeString(state, limit);
            assertEquals(limit, launcher.hostRead(state));
            Files.writeString(state, limit + "x");
            assertThrows(IOException.class, () -> launcher.hostRead(state));
        } finally {
            try (var paths = Files.walk(work)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
    }
}
