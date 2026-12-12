/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Comparator;

/** Materializes only the trusted JDK security configuration, including distro file aliases. */
final class RunnerSecurityConfiguration {
    private static final int MAX_FILE_BYTES = 1024 * 1024;
    private static final int MAX_TOTAL_BYTES = 4 * MAX_FILE_BYTES;
    private RunnerSecurityConfiguration() { }

    static Path copy(Path javaHome, Path stage) throws IOException {
        Path source = javaHome.resolve("conf/security");
        if (!Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) throw new IOException("JDK security directory missing or aliased");
        Path target = Files.createDirectory(stage.resolve("security"));
        int total = 0;
        try (var walk = Files.walk(source)) {
            var paths = walk.iterator(); int count = 0;
            while (paths.hasNext()) {
                Path file = paths.next();
                if (++count > 128 || source.relativize(file).getNameCount() > 8) throw new IOException("JDK security configuration exceeds entry budget");
                if (file.equals(source)) continue;
                Path destination = target.resolve(source.relativize(file));
                if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) Files.createDirectory(destination);
                else {
                    // Distribution JDKs link individual configuration files into /etc.
                    // Resolve only files selected by the trusted JDK tree, never arbitrary host directories.
                    if (!Files.isRegularFile(file)) throw new IOException("Unsupported JDK security configuration entry");
                    byte[] data;
                    try (var input = Files.newInputStream(file)) { data = input.readNBytes(Math.min(MAX_FILE_BYTES, MAX_TOTAL_BYTES - total) + 1); }
                    total += data.length;
                    if (data.length > MAX_FILE_BYTES || total > MAX_TOTAL_BYTES) throw new IOException("JDK security configuration exceeds byte budget");
                    Files.write(destination, data);
                }
            }
        }
        if (!Files.isRegularFile(target.resolve("java.security"), LinkOption.NOFOLLOW_LINKS)) throw new IOException("JDK java.security missing");
        return target;
    }

    static void remove(Path stage) throws IOException {
        Path target = stage.resolve("security");
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        try (var walk = Files.walk(target)) {
            for (Path path : walk.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
        }
    }
}
