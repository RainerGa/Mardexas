/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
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
}
