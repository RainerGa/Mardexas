/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;

/** Bounded package verification performed without loading plugin classes or extracting paths. */
public final class PluginPackages {
    private static final int MAX_JAR_BYTES = 16 * 1024 * 1024;
    private static final byte[] DOMAIN = "Mardexas plugin package v1\0".getBytes(StandardCharsets.UTF_8);
    // RFC 8410 SubjectPublicKeyInfo for Ed25519, followed by its 32-byte public key.
    private static final byte[] ED25519_DER_PREFIX = {0x30, 0x2a, 0x30, 0x05, 0x06, 0x03,
            0x2b, 0x65, 0x70, 0x03, 0x21, 0x00};

    private PluginPackages() { }

    /** Parsed API identifiers outside the contracts supported by this host. */
    public static final class UnsupportedApiException extends IOException {
        private static final long serialVersionUID = 1L;
        private final int version;
        private final int revision;

        private UnsupportedApiException(int version, int revision) {
            super("Unsupported API contract");
            this.version = version;
            this.revision = revision;
        }

        /** Major API version requested by the package. */
        public int version() { return version; }

        /** Minimum revision requested by the package. */
        public int revision() { return revision; }
    }

    /** Verified in-memory package. Accessors return copies to preserve the signature boundary. */
    public record Verified(PluginManifest manifest, byte[] jar) {
        /** Copies the verified executable bytes. */
        public Verified { jar = jar.clone(); }
        /** Returns an independent copy of the verified executable bytes. */
        @Override public byte[] jar() { return jar.clone(); }
    }

    /** Verifies the three required entries and optional publisher key in a bounded ZIP. */
    public static Verified verify(byte[] archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        return verifyPackage(archive, policy).plugin();
    }

    /** Verified package together with signed, versioned capability metadata. */
    public record VerifiedPackage(Verified plugin, PluginPackageMetadata metadata) {
        /** Ensures metadata belongs to the verified executable. */
        public VerifiedPackage {
            java.util.Objects.requireNonNull(plugin);
            java.util.Objects.requireNonNull(metadata);
            if (!plugin.manifest().equals(metadata.manifest())) throw new IllegalArgumentException("Metadata mismatch");
        }
    }

    /** A legacy package requires a separately supplied public key before it can be inspected. */
    public static final class MissingPublisherKeyException extends IOException {
        private static final long serialVersionUID = 1L;

        private MissingPublisherKeyException() {
            super("A publisher public key is required");
        }
    }

    /** Cryptographically verified metadata and the candidate publisher key for a trust decision. */
    public record Inspection(PluginPackageMetadata metadata, PublicKey publisherKey) { }

    /**
     * Inspects a package for a user trust decision. Uses its embedded public key or an externally
     * supplied key for a legacy package. A valid signature proves possession of the signing key;
     * the caller must establish trust in the publisher independently.
     */
    public static Inspection inspect(byte[] archive, PublicKey candidate)
            throws IOException, GeneralSecurityException {
        var files = readFiles(archive);
        var metadata = readMetadata(files.get("manifest.json"));
        PublicKey publisherKey = resolvePublisherKey(files, candidate == null ? null : readPublisherKey(candidate.getEncoded()));
        if (publisherKey == null) throw new MissingPublisherKeyException();
        verifySignature(files, publisherKey);
        return new Inspection(metadata, publisherKey);
    }

    /** Parses a bounded, canonical X.509 DER encoded Ed25519 public key. */
    public static PublicKey readPublisherKey(byte[] encoded) throws GeneralSecurityException {
        if (encoded == null || encoded.length != ED25519_DER_PREFIX.length + 32
                || !Arrays.equals(encoded, 0, ED25519_DER_PREFIX.length,
                        ED25519_DER_PREFIX, 0, ED25519_DER_PREFIX.length)) {
            throw new InvalidKeyException("Publisher key must use canonical DER encoding");
        }
        return KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(encoded));
    }

    /** Verifies signature and retains v2 optional permission declarations. */
    public static VerifiedPackage verifyPackage(byte[] archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        return verifyPackageDetails(archive, policy).verified();
    }

    /** Additional signed metadata without changing existing record patterns. */
    public record VerifiedPackageDetails(VerifiedPackage verified, PluginPackageMetadata.NetworkConfiguration networkConfiguration) { }

    public static VerifiedPackageDetails verifyPackageDetails(byte[] archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        return verifyForActivation(archive, policy).details();
    }

    /** Retains the signed contract revision for runtime feature checks. */
    public record ActivationPackage(VerifiedPackageDetails details, int minimumApiRevision, Map<String, String> preferredShortcuts) {
        public ActivationPackage(VerifiedPackageDetails details, int minimumApiRevision) {
            this(details, minimumApiRevision, Map.of());
        }
        public ActivationPackage {
            preferredShortcuts = Map.copyOf(preferredShortcuts);
        }
    }

    public static ActivationPackage verifyForActivation(byte[] archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        var files = readFiles(archive);
        var details = readManifestDetails(files.get("manifest.json"));
        var metadata = details.metadata();
        var manifest = metadata.manifest();
        policy.authorize(manifest);
        var publisherKey = resolvePublisherKey(files, policy.publishers().get(manifest.publisher()));
        verifySignature(files, publisherKey);
        return new ActivationPackage(new VerifiedPackageDetails(
                new VerifiedPackage(new Verified(manifest, files.get("plugin.jar")), metadata),
                details.networkConfiguration()), details.minimumApiRevision(), details.preferredShortcuts());
    }

    private static Map<String, byte[]> readFiles(byte[] archive) throws IOException {
        if (archive.length > MAX_JAR_BYTES + 131072) throw new IOException("Package too large");
        Map<String, PluginArchive.Entry> directory = PluginArchive.inspect(archive);
        Map<String, byte[]> files = new HashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (!directory.containsKey(name) || files.containsKey(name) || entry.isDirectory()) {
                    throw new IOException("Unexpected package entry");
                }
                int limit = PluginArchive.limit(name);
                byte[] content = zip.readNBytes(limit + 1);
                if (content.length > limit) throw new IOException("Package entry too large");
                var expected = directory.get(name);
                if (expected == null || content.length != expected.size() || entry.getCrc() != expected.crc()
                        || entry.getCompressedSize() != expected.compressed()) throw new IOException("ZIP entry mismatch");
                files.put(name, content);
            }
        }
        if (!files.keySet().equals(directory.keySet())
                || !files.keySet().containsAll(Set.of("manifest.json", "plugin.jar", "signature.ed25519"))) {
            throw new IOException("Incomplete package");
        }
        return files;
    }

    private static PublicKey resolvePublisherKey(Map<String, byte[]> files, PublicKey candidate)
            throws GeneralSecurityException {
        if (!files.containsKey("publisher-public.der")) return candidate;
        var embedded = readPublisherKey(files.get("publisher-public.der"));
        if (candidate != null && !Arrays.equals(candidate.getEncoded(), embedded.getEncoded())) {
            throw new SecurityException("Embedded publisher key differs from the trusted key");
        }
        return embedded;
    }

    private static void verifySignature(Map<String, byte[]> files, PublicKey publisherKey)
            throws GeneralSecurityException {
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(publisherKey);
        verifier.update(signaturePayload(files.get("manifest.json"), files.get("plugin.jar")));
        if (!verifier.verify(files.get("signature.ed25519"))) throw new SecurityException("Invalid plugin signature");
    }

    /** Parses bounded strict UTF-8 metadata without loading executable code. */
    public static PluginManifest readManifest(byte[] metadata) throws IOException {
        return readMetadata(metadata).manifest();
    }

    /** Parses both signed contracts while preserving the original v1 record layout. */
    public static PluginPackageMetadata readMetadata(byte[] metadata) throws IOException {
        return readManifestDetails(metadata).metadata();
    }

    private record ManifestDetails(PluginPackageMetadata metadata, PluginPackageMetadata.NetworkConfiguration networkConfiguration, int minimumApiRevision, Map<String, String> preferredShortcuts) { }

    private static ManifestDetails readManifestDetails(byte[] metadata) throws IOException {
        if (metadata.length > 65536) throw new IOException("Manifest too large");
        String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(metadata)).toString();
        PluginManifest manifest;
        Set<String> optionalPermissions = new java.util.HashSet<>();
        PluginPackageMetadata.NetworkConfiguration networkConfiguration = null;
        Map<String, String> shortcuts = new HashMap<>();
        try (var reader = new JsonReader(new InputStreamReader(
                new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8)), StandardCharsets.UTF_8))) {
            reader.setStrictness(Strictness.STRICT);
            reader.setNestingLimit(32);
            Map<String, String> fields = new HashMap<>();
            Set<String> permissions = new java.util.HashSet<>();
            Set<String> seen = new java.util.HashSet<>();
            int apiVersion = -1;
            int minimumApiRevision = 1;
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if (!seen.add(name)) throw new IOException("Duplicate manifest field");
                switch (name) {
                    case "id", "version", "publisher", "entryPoint" -> {
                        if (reader.peek() != JsonToken.STRING) throw new IOException("Expected manifest string");
                        fields.put(name, reader.nextString());
                    }
                    case "apiVersion", "minimumApiRevision" -> {
                        if (reader.peek() != JsonToken.NUMBER) throw new IOException("Expected API version number");
                        String number = reader.nextString();
                        if (!number.matches("0|[1-9][0-9]{0,8}")) throw new IOException("Expected API version integer");
                        if (name.equals("apiVersion")) apiVersion = Integer.parseInt(number);
                        else minimumApiRevision = Integer.parseInt(number);
                    }
                    case "preferredShortcuts" -> {
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String id = reader.nextName();
                            if (shortcuts.size() >= 32 || !id.matches("[a-zA-Z][a-zA-Z0-9._-]{0,127}")
                                    || reader.peek() != JsonToken.STRING) throw new IOException("Invalid shortcut id");
                            String key = reader.nextString();
                            if (!key.matches("(Shortcut|Ctrl|Meta)([+]Shift)?[+][A-Z0-9]")
                                    || shortcuts.putIfAbsent(id, key) != null) throw new IOException("Invalid shortcut");
                        }
                        reader.endObject();
                    }
                    case "networkConfiguration" -> {
                        Map<String, String> description = new HashMap<>();
                        reader.beginObject();
                        while (reader.hasNext()) {
                            String key = reader.nextName();
                            if (!Set.of("title", "endpointExample", "parameterLabel", "parameterExample").contains(key)
                                    || reader.peek() != JsonToken.STRING || description.putIfAbsent(key, reader.nextString()) != null)
                                throw new IOException("Invalid network configuration field");
                        }
                        reader.endObject();
                        networkConfiguration = new PluginPackageMetadata.NetworkConfiguration(description.get("title"),
                                description.get("endpointExample"), description.get("parameterLabel"), description.get("parameterExample"));
                    }
                    case "permissions", "optionalPermissions" -> {
                        Set<String> target = name.equals("permissions") ? permissions : optionalPermissions;
                        reader.beginArray();
                        while (reader.hasNext()) {
                            if (target.size() >= PluginManifest.supportedPermissions(2).size() || reader.peek() != JsonToken.STRING
                                    || !target.add(reader.nextString())) throw new IOException("Invalid permissions");
                        }
                        reader.endArray();
                    }
                    default -> throw new IOException("Unknown manifest field");
                }
            }
            reader.endObject();
            if (!seen.containsAll(Set.of("id", "version", "apiVersion", "publisher", "entryPoint", "permissions"))
                    || reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Incomplete manifest");
            if (!PluginApi.supports(apiVersion, minimumApiRevision)) throw new UnsupportedApiException(apiVersion, minimumApiRevision);
            if (apiVersion == 1 && seen.contains("optionalPermissions")) throw new IOException("Optional permissions require API v2");
            if (seen.contains("preferredShortcuts") && (apiVersion != 2 || minimumApiRevision < 13
                    || !permissions.contains("commands"))) throw new IOException("Shortcuts require v2 revision 13 and commands");
            if (networkConfiguration != null && (apiVersion != 2 || minimumApiRevision < 7))
                throw new IOException("Network configuration metadata requires v2 revision 7");
            // v2 revision 1 inherits all v1 revision 10 services.
            int serviceRevision = apiVersion == 2 ? PluginApi.REVISION : minimumApiRevision;
            if (serviceRevision < 9 && permissions.contains("document.caret.read")) {
                throw new IOException("Caret reads require API revision 9");
            }
            if (serviceRevision < 3 && java.util.Arrays.stream(PluginRenderers.Kind.values())
                    .anyMatch(kind -> permissions.contains(kind.permission()))) throw new IOException("Renderers require API revision 3");
            if (serviceRevision < 4 && permissions.contains(PluginDocument.PERMISSION)) {
                throw new IOException("Rich content requires API revision 4");
            }
            if (permissions.contains(PluginFieldModelExport.PERMISSION)
                    && (serviceRevision < 6 || !permissions.contains(PluginModelExport.PERMISSION))) {
                throw new IOException("Stored fields require API revision 6 and content.model");
            }
            if (permissions.contains(PluginResources.PERMISSION)
                    && (serviceRevision < 7 || !permissions.contains(PluginFieldModelExport.PERMISSION)
                    || !permissions.contains(PluginModelExport.PERMISSION))) {
                throw new IOException("Resource exports require revision 7, model and field grants");
            }
            if (permissions.contains(PluginStreamExport.PERMISSION)
                    && (serviceRevision < 8 || !permissions.containsAll(Set.of("file.export", "document.read",
                    "content.model", "content.fields", "content.resources")))) {
                throw new IOException("Stream exports require revision 8 and resource export grants");
            }
            if (permissions.contains(PluginSourceExport.PERMISSION)
                    && (serviceRevision < 10 || !permissions.contains(PluginStreamExport.PERMISSION))) {
                throw new IOException("Source exports require revision 10 and stream export grants");
            }
            if (serviceRevision < 5 && permissions.contains(PluginModelExport.PERMISSION)) {
                throw new IOException("Model export requires API revision 5");
            }
            manifest = new PluginManifest(fields.get("id"), fields.get("version"), apiVersion,
                    fields.get("publisher"), fields.get("entryPoint"), permissions);
            if (networkConfiguration != null && !permissions.contains("net.http.async") && !optionalPermissions.contains("net.http.async"))
                throw new IOException("Network configuration requires asynchronous HTTP");
            return new ManifestDetails(new PluginPackageMetadata(manifest, optionalPermissions), networkConfiguration, minimumApiRevision, shortcuts);
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid manifest", invalid);
        }
    }

    /** Exact domain-separated, length-prefixed bytes to sign with Ed25519. */
    public static byte[] signaturePayload(byte[] manifest, byte[] jar) {
        if (manifest.length > 65536 || jar.length > MAX_JAR_BYTES) throw new IllegalArgumentException("Package too large");
        return ByteBuffer.allocate(DOMAIN.length + 8 + manifest.length + jar.length)
                .put(DOMAIN).putInt(manifest.length).put(manifest).putInt(jar.length).put(jar).array();
    }
}
