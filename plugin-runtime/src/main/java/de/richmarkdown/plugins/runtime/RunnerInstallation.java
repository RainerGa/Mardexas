/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Resolves only this host installation's runtime and broker, never plugin supplied dependencies. */
record RunnerInstallation(Path javaHome, List<Path> classpath, Path guard) {
    RunnerInstallation { classpath = List.copyOf(classpath); }
    static RunnerInstallation current(Path workDirectory, String library) throws IOException {
        boolean nativeImage = "runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"));
        NativeRunnerInstallation nativeRunner = nativeImage ? NativeRunnerInstallation.current() : null;
        Path installedJavaHome = nativeImage ? nativeRunner.javaHome() : installedJavaHome();
        Path cache = workDirectory.resolve("native");
        Files.createDirectories(cache);
        if (Files.isSymbolicLink(cache)) throw new IOException("Invalid native sandbox cache");
        byte[] bytes;
        try (var input = RunnerInstallation.class.getResourceAsStream("native/" + library)) {
            if (input == null) throw new IOException("Native sandbox guard not installed");
            bytes = input.readAllBytes();
        }
        try {
            String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
            Path guard = cache.resolve(hash + "-" + library);
            if (!Files.exists(guard)) {
                Path temporary = Files.createTempFile(cache, ".guard-", ".tmp");
                try {
                    Files.write(temporary, bytes);
                    Files.move(temporary, guard, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                            java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(temporary); }
            }
            if (!java.util.Arrays.equals(bytes, Files.readAllBytes(guard))) throw new IOException("Sandbox guard modified");
            var classpath = new java.util.LinkedHashSet<Path>();
            var runnerSource = PluginRunner.class.getProtectionDomain().getCodeSource();
            boolean linkedImage = runnerSource == null || "jrt".equals(runnerSource.getLocation().getProtocol());
            if (nativeImage) {
                classpath.addAll(nativeRunner.classpath());
            } else if (linkedImage) {
                Path runtimeParent = installedJavaHome.getParent();
                if (runtimeParent == null) throw new IOException("Linked runtime installation parent missing");
                Path packaged = runtimeParent.resolve("plugin-runner");
                for (var component : java.util.Map.of("plugin-runtime", PluginRunner.class,
                        "plugin-sdk", de.richmarkdown.plugins.Plugin.class, "gson", com.google.gson.Gson.class).entrySet()) {
                    var descriptor = component.getValue().getModule().getDescriptor();
                    if (descriptor == null) throw new IOException("Linked runner module metadata missing");
                    String version = descriptor.rawVersion().orElseThrow(() -> new IOException("Runner module version missing"));
                    if (!version.matches("[A-Za-z0-9._-]{1,128}")) throw new IOException("Invalid runner version");
                    Path jar = packaged.resolve(component.getKey() + "-" + version + ".jar");
                    if (!Files.isRegularFile(jar, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw new IOException("Packaged runner JAR missing");
                    classpath.add(jar);
                }
            } else {
                for (Class<?> type : List.of(PluginRunner.class, de.richmarkdown.plugins.Plugin.class, com.google.gson.Gson.class)) {
                    var source = type.getProtectionDomain().getCodeSource();
                    if (source == null) throw new IOException("Runner installation is incomplete");
                    classpath.add(Path.of(source.getLocation().toURI()));
                }
            }
            return new RunnerInstallation(installedJavaHome, List.copyOf(classpath), guard);
        } catch (java.security.NoSuchAlgorithmException | java.net.URISyntaxException invalid) {
            throw new IOException("Invalid sandbox installation", invalid);
        }
    }

    private static Path installedJavaHome() throws IOException {
        String home = System.getProperty("java.home");
        if (home == null || home.isBlank()) throw new IOException("Plugin Java runtime not installed");
        Path path = Path.of(home).toRealPath();
        String executable = System.getProperty("os.name").startsWith("Windows") ? "bin/java.exe" : "bin/java";
        if (!Files.isExecutable(path.resolve(executable))) throw new IOException("Plugin Java launcher not installed");
        return path;
    }
}
