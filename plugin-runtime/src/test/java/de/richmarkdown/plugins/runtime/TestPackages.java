/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

final class TestPackages {
    final KeyPair key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    final PluginPolicy policy;
    final PluginManifest manifest;
    TestPackages() throws Exception {
        this(Set.of("document.read", "document.edit", "document.format", "document.paragraphs", "document.structure", "document.tables",
                "document.links", "document.images", "document.blocks", "document.history", "document.selection", "document.events", "views", "commands", "settings"));
    }
    TestPackages(Set<String> permissions) throws Exception {
        policy = new PluginPolicy(Map.of("test", key.getPublic()), Set.of("test.plugin"), Set.of(), permissions);
        manifest = new PluginManifest("test.plugin", "1.0.0", 1, "test", FixturePlugin.class.getName(), permissions);
    }

    byte[] archive() throws Exception {
        var metadata = PluginWire.JSON.toJsonTree(manifest).getAsJsonObject();
        if (java.util.Arrays.stream(PluginRenderers.Kind.values()).anyMatch(kind -> manifest.permissions().contains(kind.permission()))) {
            metadata.addProperty("minimumApiRevision", 3);
        }
        if (manifest.permissions().contains(PluginDocument.PERMISSION)) metadata.addProperty("minimumApiRevision", 4);
        if (manifest.permissions().contains(PluginModelExport.PERMISSION)) metadata.addProperty("minimumApiRevision", 5);
        if (manifest.permissions().contains(PluginFieldModelExport.PERMISSION)) metadata.addProperty("minimumApiRevision", 6);
        if (manifest.permissions().contains(PluginResources.PERMISSION)) metadata.addProperty("minimumApiRevision", 7);
        if (manifest.permissions().contains(PluginStreamExport.PERMISSION)) metadata.addProperty("minimumApiRevision", 8);
        if (manifest.permissions().contains("document.caret.read")) metadata.addProperty("minimumApiRevision", 9);
        if (manifest.permissions().contains(PluginSourceExport.PERMISSION)) metadata.addProperty("minimumApiRevision", 10);
        return archive(PluginWire.JSON.toJson(metadata).getBytes(StandardCharsets.UTF_8));
    }

    /** Signs deliberately invalid metadata as well, to exercise verification rather than packaging. */
    byte[] archive(byte[] metadata) throws Exception {
        var jarBytes = new ByteArrayOutputStream();
        String resource = FixturePlugin.class.getName().replace('.', '/') + ".class";
        try (var jar = new JarOutputStream(jarBytes); var input = FixturePlugin.class.getResourceAsStream("/" + resource)) {
            jar.putNextEntry(new JarEntry(resource));
            java.util.Objects.requireNonNull(input).transferTo(jar);
            jar.closeEntry();
        }
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(PluginPackages.signaturePayload(metadata, jarBytes.toByteArray()));
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : Map.of("manifest.json", metadata, "plugin.jar", jarBytes.toByteArray(),
                    "signature.ed25519", signer.sign()).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey())); zip.write(entry.getValue()); zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    Path write(Path directory) throws Exception {
        Path archive = directory.resolve("test.mpx");
        Files.write(archive, archive());
        return archive;
    }
}
