/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Fixed companion installation for a native host; never searches PATH or the working directory. */
record NativeRunnerInstallation(Path javaHome, List<Path> classpath) {
    NativeRunnerInstallation { classpath = List.copyOf(classpath); }

    static NativeRunnerInstallation current() throws IOException {
        String executable = ProcessHandle.current().info().command()
                .orElseThrow(() -> new IOException("Native executable location unavailable"));
        return beside(Path.of(executable));
    }

    static NativeRunnerInstallation beside(Path executable) throws IOException {
        Path parent = executable.toRealPath().getParent();
        if (parent == null) throw new IOException("Native executable installation missing");
        Path runner = parent.resolve("plugin-runner");
        requireDirectory(runner);
        Path java = runner.resolve("java");
        requireDirectory(java);
        requireDirectory(java.resolve("bin"));
        Path launcher = java.resolve(System.getProperty("os.name").startsWith("Windows") ? "bin/java.exe" : "bin/java");
        requireFile(launcher);
        if (!Files.isExecutable(launcher)) throw new IOException("Plugin Java launcher not executable");
        var jars = new ArrayList<Path>();
        for (String component : List.of("plugin-sdk", "plugin-runtime", "gson")) {
            Path jar = runner.resolve(component + ".jar");
            requireFile(jar);
            jars.add(jar.toRealPath());
        }
        return new NativeRunnerInstallation(java.toRealPath(), jars);
    }

    private static void requireDirectory(Path path) throws IOException {
        if (!Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Native plugin installation directory missing");
    }

    private static void requireFile(Path path) throws IOException {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Native plugin installation file missing");
    }
}
