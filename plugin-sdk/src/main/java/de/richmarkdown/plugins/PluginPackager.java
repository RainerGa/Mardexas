/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.Signature;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Offline publisher tooling. Private keys are never embedded in plugins or the editor. */
public final class PluginPackager {
    private PluginPackager() { }

    /** Signs the original manifest bytes and JAR, producing the three-entry package format. */
    public static byte[] sign(byte[] manifest, byte[] jar, PrivateKey publisherKey)
            throws IOException, GeneralSecurityException {
        PluginPackages.readManifest(manifest);
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(publisherKey);
        signer.update(PluginPackages.signaturePayload(manifest, jar));
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            entry(zip, "manifest.json", manifest);
            entry(zip, "plugin.jar", jar);
            entry(zip, "signature.ed25519", signer.sign());
        }
        return bytes.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        var entry = new ZipEntry(name);
        entry.setTime(0);
        zip.putNextEntry(entry);
        zip.write(bytes);
        zip.closeEntry();
    }

    /** Usage: manifest.json plugin.jar publisher-private.pk8 output.mpx (output must not exist). */
    public static void main(String[] args) throws IOException, GeneralSecurityException {
        if (args.length != 4) throw new IllegalArgumentException(
                "Usage: PluginPackager manifest.json plugin.jar publisher-private.pk8 output.mpx");
        byte[] keyBytes = read(Path.of(args[2]), 4096);
        PrivateKey key;
        try { key = KeyFactory.getInstance("Ed25519").generatePrivate(new PKCS8EncodedKeySpec(keyBytes)); }
        finally { java.util.Arrays.fill(keyBytes, (byte) 0); }
        byte[] archive = sign(read(Path.of(args[0]), 65536), read(Path.of(args[1]), 16 * 1024 * 1024), key);
        Files.write(Path.of(args[3]), archive, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
    }

    private static byte[] read(Path file, int maximum) throws IOException {
        try (var input = Files.newInputStream(file)) {
            byte[] bytes = input.readNBytes(maximum + 1);
            if (bytes.length > maximum) throw new IOException("Publisher input exceeds package limit");
            return bytes;
        }
    }
}
