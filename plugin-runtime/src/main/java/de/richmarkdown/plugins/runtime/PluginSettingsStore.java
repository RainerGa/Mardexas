/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginSettings;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.ConcurrentModificationException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.Semaphore;
import java.util.function.BooleanSupplier;

/** Host-owned, bounded and revision-checked persistence. No settings paths are supplied by a plugin. */
final class PluginSettingsStore {
    private static final int MAX_FILE_BYTES = 512 * 1024;
    private static final Semaphore[] LOCKS = new Semaphore[32];
    static { for (int index = 0; index < LOCKS.length; index++) LOCKS[index] = new Semaphore(1); }
    private final Path directory;

    PluginSettingsStore(Path directory) throws IOException {
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Settings directory must not be a symbolic link");
        this.directory = directory.toRealPath();
    }

    static String owner(String pluginId, PublicKey publisher) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(pluginId.getBytes(StandardCharsets.UTF_8));
            digest.update((byte) 0);
            return HexFormat.of().formatHex(digest.digest(publisher.getEncoded()));
        } catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA-256 unavailable", unavailable); }
    }

    PluginSettings.Snapshot read(String owner, PluginSettings.Schema schema) throws IOException {
        var stored = readRaw(path(owner));
        return new PluginSettings.Snapshot(stored.revision(), schema.resolve(stored.values()));
    }

    PluginSettings.Snapshot write(String owner, PluginSettings.Schema schema, PluginSettings.Update update,
            BooleanSupplier authorized) throws IOException {
        schema.validate(update.values());
        Semaphore stripe = LOCKS[Math.floorMod(owner.hashCode(), LOCKS.length)];
        if (!stripe.tryAcquire()) throw new IOException("Settings store busy");
        try {
            Path destination = path(owner);
            try (var channel = FileChannel.open(directory.resolve(owner + ".lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.tryLock()) {
                if (lock == null) throw new IOException("Settings store busy");
                requireAuthorized(authorized);
                var current = readRaw(destination);
                if (current.revision() != update.expectedRevision()) throw new ConcurrentModificationException("Settings revision changed");
                if (current.revision() == PluginSettings.MAX_REVISION) throw new IOException("Settings revision exhausted");
                var next = new PluginSettings.Snapshot(current.revision() + 1, update.values());
                byte[] bytes = PluginWire.JSON.toJson(next).getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_FILE_BYTES) throw new IOException("Settings file too large");
                Path temporary = Files.createTempFile(directory, ".settings-", ".tmp");
                try {
                    try (var output = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                        ByteBuffer buffer = ByteBuffer.wrap(bytes);
                        while (buffer.hasRemaining()) output.write(buffer);
                        output.force(true);
                    }
                    requireAuthorized(authorized);
                    Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(temporary); }
                return next;
            } catch (OverlappingFileLockException busy) { throw new IOException("Settings store busy", busy); }
        } finally { stripe.release(); }
    }

    private Path path(String owner) throws IOException {
        if (owner == null || !owner.matches("[0-9a-f]{64}") || Files.isSymbolicLink(directory)
                || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid settings store");
        return directory.resolve(owner + ".json");
    }

    private static PluginSettings.Snapshot readRaw(Path file) throws IOException {
        byte[] bytes;
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(MAX_FILE_BYTES + 1);
        } catch (NoSuchFileException missing) { return new PluginSettings.Snapshot(0, Map.of()); }
        if (bytes.length == 0 || bytes.length > MAX_FILE_BYTES) throw new IOException("Invalid settings file size");
        try {
            byte[] framed = ByteBuffer.allocate(bytes.length + 4).putInt(bytes.length).put(bytes).array();
            var object = JsonFrames.read(new ByteArrayInputStream(framed)).getAsJsonObject();
            PluginWire.fields(object, "revision", "values");
            long revision = PluginWire.revision(object.get("revision"));
            var values = new HashMap<String, String>();
            var raw = object.getAsJsonObject("values");
            if (raw.size() > 64) throw new IOException("Too many settings values");
            for (var entry : raw.entrySet()) values.put(entry.getKey(), PluginWire.string(entry.getValue()));
            return new PluginSettings.Snapshot(revision, values);
        } catch (RuntimeException invalid) { throw new IOException("Invalid settings file", invalid); }
    }

    private static void requireAuthorized(BooleanSupplier authorized) {
        if (!authorized.getAsBoolean()) throw new SecurityException("Settings access revoked");
    }
}
