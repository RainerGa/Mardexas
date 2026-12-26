/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Properties;

/** Broker-only storage, separate from plugin-readable settings and bound to the signing key. */
final class PluginNetworkProfileStore {
    private final Path directory;

    PluginNetworkProfileStore(Path directory) throws IOException {
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        } else {
            Files.createDirectories(directory);
        }
        if (Files.isSymbolicLink(directory)) throw new IOException("Invalid network profile directory");
        this.directory = directory.toRealPath();
    }

    private Path path(String owner) throws IOException {
        if (!owner.matches("[0-9a-f]{64}") || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid network profile store");
        return directory.resolve(owner + ".properties");
    }

    PluginRegistry.HttpProfile read(String owner) throws IOException {
        var file = path(owner);
        var values = new Properties();
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(65537);
            if (data.length > 65536) throw new IOException("Network profile too large");
            values.load(new java.io.ByteArrayInputStream(data));
        } catch (NoSuchFileException missing) { return null; }
        return new PluginRegistry.HttpProfile(values.getProperty("url", ""), values.getProperty("credential", ""),
                values.getProperty("parameter", ""));
    }

    void write(String owner, PluginRegistry.HttpProfile profile) throws IOException {
        Path destination = path(owner);
        var values = new Properties();
        values.setProperty("url", profile.url());
        values.setProperty("credential", profile.bearer());
        values.setProperty("parameter", profile.parameter());
        Path temporary = Files.createTempFile(directory, ".network-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    java.util.Map<String, PluginRegistry.HttpProfile> readNamed(String owner) throws IOException {
        var file = path(owner).resolveSibling(owner + ".profiles");
        var values = new Properties();
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = input.readNBytes(262145);
            if (data.length > 262144) throw new IOException("Network profile budget");
            values.load(new java.io.ByteArrayInputStream(data));
        } catch (NoSuchFileException missing) { return java.util.Map.of(); }
        var result = new java.util.TreeMap<String, PluginRegistry.HttpProfile>();
        for (String key : values.stringPropertyNames()) {
            if (!key.endsWith(".url")) continue;
            String name = key.substring(0, key.length() - 4);
            result.put(name, new PluginRegistry.HttpProfile(values.getProperty(key),
                    values.getProperty(name + ".credential", ""), values.getProperty(name + ".parameter", "")));
        }
        if (result.size() > 32) throw new IOException("Network profile count");
        return result;
    }

    void writeNamed(String owner, java.util.Map<String, PluginRegistry.HttpProfile> profiles) throws IOException {
        if (profiles.size() > 32) throw new IOException("Network profile count");
        Path destination = path(owner).resolveSibling(owner + ".profiles");
        var values = new Properties();
        profiles.forEach((name, profile) -> {
            values.setProperty(name + ".url", profile.url());
            values.setProperty(name + ".credential", profile.bearer());
            values.setProperty(name + ".parameter", profile.parameter());
        });
        Path temporary = Files.createTempFile(directory, ".network-", ".tmp");
        try {
            try (var output = Files.newOutputStream(temporary)) { values.store(output, null); }
            if (Files.size(temporary) > 262144) throw new IOException("Network profile budget");
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }

    void clearActive(String owner) throws IOException { Files.deleteIfExists(path(owner)); }

    void clear(String owner) throws IOException {
        Files.deleteIfExists(path(owner));
        Files.deleteIfExists(path(owner).resolveSibling(owner + ".profiles"));
    }
}
