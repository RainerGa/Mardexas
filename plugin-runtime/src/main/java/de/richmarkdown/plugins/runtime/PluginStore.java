/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Offline signed-package store. No executable bytes are loaded by this class. */
public final class PluginStore {
    private static final int MAX_PACKAGE = 16 * 1024 * 1024 + 131072;
    private final Path directory;
    private final PluginSettingsStore settings;
    private final PluginNetworkProfileStore networkProfiles;

    /** Uses a host-owned directory. Its parent must be protected from untrusted writers. */
    public PluginStore(Path directory) throws IOException {
        Objects.requireNonNull(directory);
        Files.createDirectories(directory);
        if (Files.isSymbolicLink(directory)) throw new IOException("Plugin store must not be a symbolic link");
        this.directory = directory.toRealPath();
        this.settings = new PluginSettingsStore(this.directory.resolve(".settings"));
        this.networkProfiles = new PluginNetworkProfileStore(this.directory.resolve(".network"));
    }

    PluginNetworkProfileStore networkProfiles() { return networkProfiles; }

    PluginSettingsStore settings() { return settings; }

    /** Verifies first, then replaces a complete package using an atomic move on the same filesystem. */
    public synchronized PluginManifest install(Path archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        return install(readArchive(archive), null, policy);
    }

    /** Installs the exact package bytes previously inspected for consent, with an explicit identity. */
    public synchronized PluginManifest install(byte[] archive, String expectedId, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        byte[] bytes = archive.clone();
        var verified = PluginPackages.verify(bytes, policy);
        if (expectedId != null && !expectedId.equals(verified.manifest().id())) throw new SecurityException("Package identity changed");
        Path destination = packagePath(verified.manifest().id());
        Path temporary = Files.createTempFile(directory, ".install-", ".tmp");
        try {
            try (var channel = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            // No non-atomic fallback: an unsupported store filesystem fails closed.
            Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            return verified.manifest();
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    /** Re-verifies against the current policy on every activation, including publisher-key changes. */
    public synchronized PluginPackages.Verified load(String id, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        var verified = PluginPackages.verify(readArchive(packagePath(id)), policy);
        if (!id.equals(verified.manifest().id())) throw new SecurityException("Package identity mismatch");
        return verified;
    }

    synchronized PluginPackages.ActivationPackage loadForActivation(String id, PluginPolicy policy,
            DesktopPluginTrust.Snapshot snapshot) throws IOException, GeneralSecurityException {
        byte[] bytes = readArchive(packagePath(id));
        if (snapshot != null) snapshot.requireArchive(id, bytes);
        var activation = PluginPackages.verifyForActivation(bytes, policy);
        if (!id.equals(activation.details().verified().plugin().manifest().id()))
            throw new SecurityException("Package identity mismatch");
        return activation;
    }

    /** Re-verifies and retains versioned optional permission declarations. */
    public synchronized PluginPackages.VerifiedPackage loadPackage(String id, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        return loadPackageDetails(id, policy).verified();
    }

    public synchronized PluginPackages.VerifiedPackageDetails loadPackageDetails(String id, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        var details = PluginPackages.verifyPackageDetails(readArchive(packagePath(id)), policy);
        if (!id.equals(details.verified().plugin().manifest().id())) throw new SecurityException("Package identity mismatch");
        return details;
    }

    /** Re-verifies an installed package against the effective desktop trust including its approved bytes. */
    public synchronized PluginPackages.Verified load(String id, DesktopPluginTrust.Snapshot snapshot)
            throws IOException, GeneralSecurityException {
        return loadPackage(id, snapshot).plugin();
    }

    /** Re-verifies installed bytes and retains metadata using the desktop trust snapshot. */
    public synchronized PluginPackages.VerifiedPackage loadPackage(String id, DesktopPluginTrust.Snapshot snapshot)
            throws IOException, GeneralSecurityException {
        return loadPackageDetails(id, snapshot).verified();
    }

    public synchronized PluginPackages.VerifiedPackageDetails loadPackageDetails(String id, DesktopPluginTrust.Snapshot snapshot)
            throws IOException, GeneralSecurityException {
        byte[] bytes = readArchive(packagePath(id));
        snapshot.requireArchive(id, bytes);
        var details = PluginPackages.verifyPackageDetails(bytes, snapshot.policy(id));
        if (!id.equals(details.verified().plugin().manifest().id())) throw new SecurityException("Package identity mismatch");
        return details;
    }

    synchronized void changePermissions(String id, DesktopPluginTrust trust, DesktopPluginTrust.Snapshot expected,
            java.util.Set<String> selected) throws IOException, GeneralSecurityException {
        trust.changePermissions(id, readArchive(packagePath(id)), expected, selected);
    }

    /** Returns installed identities without trusting their unsigned filenames as metadata. */
    public synchronized List<String> installedIds() throws IOException {
        var ids = new ArrayList<String>();
        try (var files = Files.list(directory)) {
            for (Path path : files.toList()) {
                Path filename = path.getFileName();
                if (filename == null) throw new IOException("Invalid plugin store entry");
                String name = filename.toString();
                if (name.endsWith(".mpx") && Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                    String id = name.substring(0, name.length() - 4);
                    if (validId(id)) ids.add(id);
                }
            }
        }
        ids.sort(String::compareTo);
        return List.copyOf(ids);
    }

    /** Removes the installed package. A registry must stop its active process before calling this. */
    public synchronized void remove(String id) throws IOException { Files.deleteIfExists(packagePath(id)); }

    private Path packagePath(String id) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid plugin ID");
        return directory.resolve(id + ".mpx");
    }

    private static boolean validId(String id) { return id != null && id.matches("[a-z][a-z0-9.-]{2,127}"); }

    /** Reads a bounded MPX without following a symbolic link. */
    public static byte[] readArchive(Path file) throws IOException {
        if (!Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
            throw new IOException("Plugin package must be a regular file");
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_PACKAGE + 1);
            if (bytes.length > MAX_PACKAGE) throw new IOException("Package too large");
            return bytes;
        }
    }
}
