/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonObject;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.PluginServicePolicy;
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
import java.security.GeneralSecurityException;
import java.security.PublicKey;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Desktop trust decisions. A central administrator policy takes precedence over all local grants. */
public final class DesktopPluginTrust {
    private static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_GRANTS = 256;
    private static final PluginPolicy DENY = new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of());
    private final Path directory;
    private final SystemPolicySource system;

    @FunctionalInterface
    interface SystemPolicySource {
        PluginPolicyFiles.DesktopPolicy read() throws IOException, GeneralSecurityException;
    }

    /** Uses the fixed system trust source and the current desktop profile's plugin directory. */
    public DesktopPluginTrust(Path profilePluginsDirectory) throws IOException {
        this(profilePluginsDirectory, PluginPolicyFiles::readOptionalSystem);
    }

    DesktopPluginTrust(Path profilePluginsDirectory, SystemPolicySource system) throws IOException {
        Files.createDirectories(profilePluginsDirectory);
        if (Files.isSymbolicLink(profilePluginsDirectory)) throw new IOException("Plugin trust directory must not be a symbolic link");
        this.directory = profilePluginsDirectory.toRealPath();
        this.system = Objects.requireNonNull(system);
    }

    private record Grant(PluginPolicy policy, String hash) { }

    /** An immutable effective trust snapshot; local decisions are independently scoped to each plugin. */
    public static final class Snapshot {
        private final PluginPolicyFiles.DesktopPolicy central;
        private final Map<String, Grant> local;

        private Snapshot(PluginPolicyFiles.DesktopPolicy central, Map<String, Grant> local) {
            this.central = central;
            this.local = Map.copyOf(local);
        }

        /** Whether a central policy controls all trust decisions. */
        public boolean managed() { return central != null && central.services() != null; }

        /** Effective policy for a particular plugin ID. */
        public PluginPolicy policy(String id) {
            var grant = local.get(id);
            return managed() ? central.services().trust() : grant == null ? DENY : grant.policy();
        }

        /** Requires the same locally approved package bytes, before signature verification. */
        void requireArchive(String id, byte[] archive) {
            if (managed()) return;
            var grant = local.get(id);
            if (grant == null || !grant.hash().equals(hash(archive))) throw new SecurityException("Package requires user consent");
        }

        boolean sameArchive(String id, Snapshot previous) {
            if (managed()) return previous.managed();
            var grant = local.get(id);
            var old = previous.local.get(id);
            return grant != null && old != null && grant.hash().equals(old.hash());
        }

        /** Plugin IDs with trust decisions; central blocked IDs are excluded. */
        public Set<String> grantedIds() {
            if (!managed()) return local.keySet();
            var ids = new HashSet<>(central.services().trust().allowedIds());
            ids.removeAll(central.services().trust().blockedIds());
            return Set.copyOf(ids);
        }

        /** Whether the profile permits installation of any plugin. */
        public boolean allowsInstallation() {
            return !managed() || central.allowInstallation() && !grantedIds().isEmpty() && !central.services().trust().publishers().isEmpty();
        }

        /** Whether the desktop may retrieve packages from the official GitHub repository. */
        public boolean allowsGitHub() {
            return allowsInstallation() && (central == null || central.allowGitHub());
        }

        /** Administrator-approved HTTP origins and path prefixes for this plugin. */
        public Set<PluginServicePolicy.Endpoint> httpEndpoints(String id) {
            return managed() ? central.services().http().getOrDefault(id, Set.of()) : Set.of();
        }

        PluginServicePolicy central() { return central == null ? null : central.services(); }

        @Override public boolean equals(Object other) {
            return other instanceof Snapshot snapshot && Objects.equals(central, snapshot.central) && local.equals(snapshot.local);
        }

        @Override public int hashCode() { return Objects.hash(central, local); }
    }

    static Snapshot denied() { return new Snapshot(new PluginPolicyFiles.DesktopPolicy(DENY.withExternalServices(Map.of()), false), Map.of()); }

    /** Reads the current system source before considering local grants. Read errors fail closed. */
    public Snapshot load() throws IOException, GeneralSecurityException {
        var central = system.read();
        if (central != null && central.services() != null) return new Snapshot(central, Map.of());
        return new Snapshot(central, readLocal());
    }

    /**
     * Records explicit user consent to verified package metadata and selected optional permissions.
     * A central policy disables this operation even if it would otherwise allow the package.
     */
    public Snapshot approve(byte[] archive, PublicKey candidate, Set<String> optionalPermissions)
            throws IOException, GeneralSecurityException {
        return approve(archive, candidate, optionalPermissions, null);
    }

    Snapshot changePermissions(String id, byte[] archive, Snapshot expected, Set<String> selected)
            throws IOException, GeneralSecurityException {
        requireLocalMode();
        if (expected.managed()) throw new SecurityException("Managed plugin");
        expected.requireArchive(id, archive);
        var verified = PluginPackages.verifyPackageDetails(archive, expected.policy(id));
        var manifest = verified.verified().metadata().manifest();
        if (!id.equals(manifest.id())) throw new SecurityException("Wrong plugin");
        return approve(archive, expected.policy(id).publishers().get(manifest.publisher()), selected, expected);
    }

    private Snapshot approve(byte[] archive, PublicKey candidate, Set<String> optionalPermissions, Snapshot expected)
            throws IOException, GeneralSecurityException {
        byte[] bytes = archive.clone();
        var inspection = PluginPackages.inspect(bytes, candidate);
        var metadata = inspection.metadata();
        Set<String> selected = Set.copyOf(optionalPermissions);
        if (!metadata.optionalPermissions().containsAll(selected)) throw new SecurityException("Undeclared optional permissions");
        PluginManifest manifest = metadata.manifest();
        var permissions = new HashSet<>(manifest.permissions());
        permissions.addAll(selected);
        var grant = new PluginPolicy(Map.of(manifest.publisher(), inspection.publisherKey()), Set.of(manifest.id()), Set.of(), permissions);
        return change(manifest.id(), new Grant(grant, hash(bytes)), expected);
    }

    void restoreApproval(String id, Snapshot previous, Snapshot approved) throws IOException, GeneralSecurityException {
        change(id, previous.local.get(id), approved);
    }

    /** Removes local consent for the selected plugin ID. */
    public Snapshot revoke(String id) throws IOException, GeneralSecurityException {
        requireId(id);
        return change(id, null, null);
    }

    private Snapshot change(String id, Grant grant, Snapshot expected) throws IOException, GeneralSecurityException {
        requireLocalMode();
        Path file = file();
        try (var channel = FileChannel.open(directory.resolve("user-trust.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS); var lock = channel.tryLock()) {
            if (lock == null) throw new IOException("Plugin trust store busy");
            requireLocalMode();
            var grants = new HashMap<>(readLocal());
            if (expected != null && !Objects.equals(expected.local.get(id), grants.get(id))) {
                throw new SecurityException("Plugin approval changed");
            }
            if (grant == null) grants.remove(id); else grants.put(id, grant);
            byte[] bytes = encode(grants);
            Path temporary = Files.createTempFile(directory, ".trust-", ".tmp");
            try {
                try (var output = FileChannel.open(temporary, StandardOpenOption.WRITE)) {
                    ByteBuffer buffer = ByteBuffer.wrap(bytes);
                    while (buffer.hasRemaining()) output.write(buffer);
                    output.force(true);
                }
                requireLocalMode();
                Files.move(temporary, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(temporary); }
        } catch (OverlappingFileLockException busy) { throw new IOException("Plugin trust store busy", busy); }
        return load();
    }

    private void requireLocalMode() throws IOException, GeneralSecurityException {
        var current = system.read();
        if (current != null && current.services() != null) throw new SecurityException("Plugin trust is administrator managed");
    }

    private Path file() throws IOException {
        if (Files.isSymbolicLink(directory) || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Invalid plugin trust directory");
        }
        return directory.resolve("user-trust.json");
    }

    private Map<String, Grant> readLocal() throws IOException, GeneralSecurityException {
        byte[] bytes;
        Path path = file();
        try {
            if (!Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).isRegularFile()) {
                throw new IOException("Local plugin trust must be a regular file");
            }
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                bytes = input.readNBytes(MAX_BYTES + 1);
            }
        } catch (NoSuchFileException missing) { return Map.of(); }
        if (bytes.length == 0 || bytes.length > MAX_BYTES) throw new IOException("Invalid plugin trust size");
        try {
            byte[] framed = ByteBuffer.allocate(bytes.length + 4).putInt(bytes.length).put(bytes).array();
            JsonObject object = JsonFrames.read(new ByteArrayInputStream(framed)).getAsJsonObject();
            PluginWire.fields(object, "grants");
            var raw = object.getAsJsonObject("grants");
            if (raw.size() > MAX_GRANTS) throw new IOException("Too many local plugin grants");
            var grants = new HashMap<String, Grant>();
            for (var entry : raw.entrySet()) {
                String id = entry.getKey(); requireId(id);
                var value = entry.getValue().getAsJsonObject();
                PluginWire.fields(value, "publisher", "key", "permissions", "sha256");
                String publisher = PluginWire.string(value.get("publisher"));
                var key = PluginPackages.readPublisherKey(Base64.getDecoder().decode(PluginWire.string(value.get("key"))));
                var permissions = new HashSet<String>();
                for (var item : value.getAsJsonArray("permissions")) {
                    if (!permissions.add(PluginWire.string(item))) throw new IOException("Duplicate plugin permission");
                }
                // Reuse manifest validation for IDs, publisher identifiers and supported permissions.
                var validated = new PluginManifest(id, "0", 2, publisher, "Plugin", permissions);
                String hash = PluginWire.string(value.get("sha256"));
                if (!hash.matches("[0-9a-f]{64}")) throw new IOException("Invalid package hash");
                grants.put(id, new Grant(new PluginPolicy(Map.of(validated.publisher(), key), Set.of(validated.id()), Set.of(), validated.permissions()), hash));
            }
            return Map.copyOf(grants);
        } catch (RuntimeException invalid) { throw new IOException("Invalid local plugin trust", invalid); }
    }

    private static byte[] encode(Map<String, Grant> grants) throws IOException {
        if (grants.size() > MAX_GRANTS) throw new IOException("Too many local plugin grants");
        var raw = new JsonObject();
        grants.forEach((id, grant) -> {
            var value = new JsonObject();
            var publisher = grant.policy().publishers().entrySet().iterator().next();
            value.addProperty("publisher", publisher.getKey());
            value.addProperty("sha256", grant.hash());
            value.addProperty("key", Base64.getEncoder().encodeToString(publisher.getValue().getEncoded()));
            value.add("permissions", PluginWire.JSON.toJsonTree(grant.policy().permissions().stream().sorted().toList()));
            raw.add(id, value);
        });
        var root = new JsonObject(); root.add("grants", raw);
        byte[] bytes = root.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Plugin trust file too large");
        return bytes;
    }

    private static String hash(byte[] archive) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive)); }
        catch (NoSuchAlgorithmException unavailable) { throw new IllegalStateException("SHA-256 unavailable", unavailable); }
    }

    private static void requireId(String id) {
        if (id == null || !id.matches("[a-z][a-z0-9.-]{2,127}")) throw new IllegalArgumentException("Invalid plugin ID");
    }
}
