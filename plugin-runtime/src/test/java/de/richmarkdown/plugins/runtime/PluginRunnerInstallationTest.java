/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledOnOs(OS.LINUX)
class PluginRunnerInstallationTest {
    @TempDir Path temporary;

    @Test void missingJavaIsRejectedWithoutSearchingTheHostPath() throws Exception {
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(null));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(" "));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome("invalid\u0000path"));
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(temporary.toString()));
        Files.createDirectory(temporary.resolve("bin"));
        Files.writeString(temporary.resolve("bin/java"), "not executable");
        assertThrows(IOException.class, () -> LinuxSandboxLauncher.requireJavaHome(temporary.toString()));
    }

    @Test void installedJavaUsesItsCanonicalInstallation() throws Exception {
        Path current = Path.of(System.getProperty("java.home")).toRealPath();
        assertEquals(current, LinuxSandboxLauncher.requireJavaHome(current.resolve(".").toString()));
    }
    @Test void nativeRunnerIsResolvedBesideTheRealExecutableAndRejectsIncompleteOrLinkedFiles() throws Exception {
        Path executable = temporary.resolve("Mardexas");
        Files.writeString(executable, "native executable");
        assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
        Path runner = Files.createDirectory(temporary.resolve("plugin-runner"));
        Path javaBin = Files.createDirectories(runner.resolve("java/bin"));
        Path launcher = Files.writeString(javaBin.resolve("java"), "launcher");
        assertTrue(launcher.toFile().setExecutable(true, true));
        for (String component : java.util.List.of("plugin-sdk", "plugin-runtime", "gson")) {
            assertThrows(IOException.class, () -> NativeRunnerInstallation.beside(executable));
            Files.writeString(runner.resolve(component + ".jar"), component);
        }
        var installation = NativeRunnerInstallation.beside(executable);
        assertEquals(javaBin.getParent().toRealPath(), installation.javaHome());
        assertEquals(3, installation.classpath().size());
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

}
