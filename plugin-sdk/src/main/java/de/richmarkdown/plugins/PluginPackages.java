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
import java.security.Signature;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipInputStream;

/** Bounded package verification performed without loading plugin classes or extracting paths. */
public final class PluginPackages {
    private static final int MAX_JAR_BYTES = 16 * 1024 * 1024;
    private static final byte[] DOMAIN = "Mardexas plugin package v1\0".getBytes(StandardCharsets.UTF_8);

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

    /** Verifies exactly manifest.json, plugin.jar and signature.ed25519 in a bounded ZIP. */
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

    /** Verifies signature and retains v2 optional permission declarations. */
    public static VerifiedPackage verifyPackage(byte[] archive, PluginPolicy policy)
            throws IOException, GeneralSecurityException {
        if (archive.length > MAX_JAR_BYTES + 131072) throw new IOException("Package too large");
        Map<String, PluginArchive.Entry> directory = PluginArchive.inspect(archive);
        Map<String, byte[]> files = new HashMap<>();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(archive), StandardCharsets.UTF_8)) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                if (!Set.of("manifest.json", "plugin.jar", "signature.ed25519").contains(name)
                        || files.containsKey(name) || entry.isDirectory()) throw new IOException("Unexpected package entry");
                int limit = PluginArchive.limit(name);
                byte[] content = zip.readNBytes(limit + 1);
                if (content.length > limit) throw new IOException("Package entry too large");
                var expected = directory.get(name);
                if (expected == null || content.length != expected.size() || entry.getCrc() != expected.crc()
                        || entry.getCompressedSize() != expected.compressed()) throw new IOException("ZIP entry mismatch");
                files.put(name, content);
            }
        }
        if (files.size() != 3) throw new IOException("Incomplete package");
        byte[] metadata = files.get("manifest.json");
        PluginManifest manifest = readManifest(metadata);
        policy.authorize(manifest);
        Signature verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(policy.publishers().get(manifest.publisher()));
        verifier.update(signaturePayload(metadata, files.get("plugin.jar")));
        if (!verifier.verify(files.get("signature.ed25519"))) throw new SecurityException("Invalid plugin signature");
        return new VerifiedPackage(new Verified(manifest, files.get("plugin.jar")), readMetadata(metadata));
    }

    /** Parses bounded strict UTF-8 metadata without loading executable code. */
    public static PluginManifest readManifest(byte[] metadata) throws IOException {
        return readMetadata(metadata).manifest();
    }

    /** Parses both signed contracts while preserving the original v1 record layout. */
    public static PluginPackageMetadata readMetadata(byte[] metadata) throws IOException {
        if (metadata.length > 65536) throw new IOException("Manifest too large");
        String json = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(metadata)).toString();
        PluginManifest manifest;
        Set<String> optionalPermissions = new java.util.HashSet<>();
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
            return new PluginPackageMetadata(manifest, optionalPermissions);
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
