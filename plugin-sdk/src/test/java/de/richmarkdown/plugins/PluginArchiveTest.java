/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic signed and unsigned attacks at both ZIP views and the manifest boundary. */
class PluginArchiveTest {
    private static final byte[] METADATA = ("{\"id\":\"example.tools\",\"version\":\"1.0\",\"apiVersion\":1,"
            + "\"publisher\":\"example\",\"entryPoint\":\"example.Tools\",\"permissions\":[\"commands\"]}")
            .getBytes(StandardCharsets.UTF_8);
    private static final byte[] JAR = {1, 2, 3, 4, 5};
    private static final List<String> NAMES = List.of("manifest.json", "plugin.jar", "signature.ed25519");
    private final KeyPair key;
    private final PluginPolicy policy;

    PluginArchiveTest() throws GeneralSecurityException {
        key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        policy = new PluginPolicy(Map.of("example", key.getPublic()), Set.of("example.tools"), Set.of(), Set.of("commands"));
    }

    @Test void acceptsPublisherOutputStoredDeflatedCommentsExtrasAndIndependentDirectoryOrder() throws Exception {
        assertArrayEquals(JAR, PluginPackages.verify(PluginPackager.sign(METADATA, JAR, key.getPrivate()), policy).jar());
        for (boolean stored : List.of(true, false)) {
            byte[] archive = archive(METADATA, JAR, signature(METADATA, JAR), stored, true);
            assertArrayEquals(JAR, PluginPackages.verify(archive, policy).jar());
            // CEN order need not match local order; offsets, names and contents still must agree.
            List<Integer> central = records(archive, 0x02014b50);
            int end = records(archive, 0x06054b50).getFirst();
            var reordered = new ByteArrayOutputStream();
            reordered.write(archive, 0, central.getFirst());
            for (int i = central.size() - 1; i >= 0; i--) {
                int start = central.get(i);
                int stop = i + 1 < central.size() ? central.get(i + 1) : end;
                reordered.write(archive, start, stop - start);
            }
            reordered.write(archive, end, archive.length - end);
            assertArrayEquals(JAR, PluginPackages.verify(reordered.toByteArray(), policy).jar());
        }
        byte[] deflated = archive(METADATA, JAR, signature(METADATA, JAR), false, false);
        assertArrayEquals(JAR, PluginPackages.verify(withoutDescriptorSignatures(deflated), policy).jar());
    }

    @Test void rejectsEveryTruncationAndUnaccountedPrefixSuffixOrConcatenatedArchive() throws Exception {
        byte[] valid = archive(METADATA, JAR, signature(METADATA, JAR), false, false);
        for (int length = 0; length < valid.length; length++) reject(Arrays.copyOf(valid, length), "truncation " + length);
        reject(concat(new byte[]{1}, valid), "prefix");
        reject(concat(valid, new byte[]{0}), "suffix");
        reject(concat(valid, valid), "concatenation");
        reject(new byte[16 * 1024 * 1024 + 131073], "compressed archive limit");
    }

    @Test void rejectsConflictingLocalCentralAndDescriptorMetadataBeforeAuthentication() throws Exception {
        byte[] valid = archive(METADATA, JAR, signature(METADATA, JAR), false, false);
        List<Integer> local = records(valid, 0x04034b50);
        List<Integer> central = records(valid, 0x02014b50);
        int end = records(valid, 0x06054b50).getFirst();
        for (int i = 0; i < 3; i++) {
            int loc = local.get(i);
            int cen = central.get(i);
            int descriptor = loc + 30 + u16(valid, loc + 26) + u16(valid, loc + 28) + u32(valid, cen + 20);
            for (int field : new int[]{0, 4, 6, 8, 10, 14, 18, 22, 26, 28, 30}) {
                mutate(valid, "local " + i + " field " + field, b -> b[loc + field] ^= 1);
            }
            for (int field : new int[]{0, 6, 8, 10, 12, 16, 20, 24, 28, 30, 32, 34, 42, 46}) {
                mutate(valid, "central " + i + " field " + field, b -> b[cen + field] ^= 1);
            }
            for (int field : new int[]{0, 4, 8, 12}) {
                mutate(valid, "descriptor " + i + " field " + field, b -> b[descriptor + field] ^= 1);
            }
            mutate(valid, "encrypted", b -> { put16(b, loc + 6, 0x809); put16(b, cen + 8, 0x809); });
            mutate(valid, "unsupported compression", b -> { put16(b, loc + 8, 99); put16(b, cen + 10, 99); });
            mutate(valid, "ZIP64 version", b -> { put16(b, loc + 4, 45); put16(b, cen + 6, 45); });
            mutate(valid, "symlink", b -> put32(b, cen + 38, 0120777L << 16));
            mutate(valid, "device", b -> put32(b, cen + 38, 0020600L << 16));
            mutate(valid, "DOS directory", b -> put32(b, cen + 38, 0x10));
            mutate(valid, "ZIP64 size", b -> put32(b, cen + 24, 0xffffffffL));
            mutate(valid, "oversized compressed length", b -> put32(b, cen + 20, 0xffffffffL));
            int otherLocal = local.get((i + 1) % 3);
            mutate(valid, "overlap", b -> put32(b, cen + 42, otherLocal));
        }
        for (int field : new int[]{0, 4, 6, 8, 10, 12, 16, 20}) {
            mutate(valid, "end field " + field, b -> b[end + field] ^= 1);
        }
        // Two directory names/offsets must not alias one local entry.
        mutate(valid, "duplicate central entry", b -> {
            int first = central.getFirst();
            int second = central.get(1);
            int length = central.get(1) - first;
            System.arraycopy(b, first, b, second, length);
        });
    }

    @Test void rejectsPathAliasesDuplicatesUnexpectedMembersAndUnsupportedExtraFields() throws Exception {
        byte[] signature = signature(METADATA, JAR);
        for (String name : List.of("../plugin.jar", "/plugin.jar", "C:\\plugin.jar", "./plugin.jar",
                "folder/plugin.jar", "plugin.jar/", "PLUGIN.JAR", "plugin.jar\u0000", "plügïn.jar", "other.file")) {
            byte[] archive = entries(List.of("manifest.json", name, "signature.ed25519"),
                    List.of(METADATA, JAR, signature), false, false);
            reject(archive, name);
        }
        for (List<String> names : List.of(List.of("manifest.json", "plugin.jar"),
                List.of("manifest.json", "plugin.jar", "signature.ed25519", "extra"))) {
            reject(entries(names, List.of(METADATA, JAR, signature, JAR).subList(0, names.size()), false, false), "member count");
        }
        byte[] valid = archive(METADATA, JAR, signature, true, false);
        // Change both names to the same length duplicate without ZipOutputStream's guard.
        int jarLocal = records(valid, 0x04034b50).get(1);
        int jarCentral = records(valid, 0x02014b50).get(1);
        mutate(valid, "local and central alias", b -> {
            b[jarLocal + 30] = '/'; b[jarCentral + 46] = '/';
        });
        byte[] extras = archive(METADATA, JAR, signature, true, true);
        int firstLocal = records(extras, 0x04034b50).getFirst();
        int firstCentral = records(extras, 0x02014b50).getFirst();
        int localExtra = firstLocal + 30 + u16(extras, firstLocal + 26);
        int centralExtra = firstCentral + 46 + u16(extras, firstCentral + 28);
        for (int tag : new int[]{1, 0x7075, 0x6375, 0x0017, 0x9901}) {
            mutate(extras, "unsupported local extra", b -> put16(b, localExtra, tag));
            mutate(extras, "unsupported central extra", b -> put16(b, centralExtra, tag));
        }
        mutate(extras, "truncated local extra", b -> put16(b, localExtra + 2, 65535));
        mutate(extras, "truncated central extra", b -> put16(b, centralExtra + 2, 65535));
    }

    @Test void rejectsCrcAndSignatureTamperingEvenWhenBothZipViewsAgree() throws Exception {
        byte[] valid = archive(METADATA, JAR, signature(METADATA, JAR), true, false);
        List<Integer> local = records(valid, 0x04034b50);
        List<Integer> central = records(valid, 0x02014b50);
        for (int i = 0; i < 3; i++) {
            int loc = local.get(i);
            int cen = central.get(i);
            int data = loc + 30 + u16(valid, loc + 26) + u16(valid, loc + 28);
            mutate(valid, "payload CRC " + i, b -> b[data] ^= 1);
            mutate(valid, "agreed wrong CRC " + i, b -> { b[loc + 14] ^= 1; b[cen + 16] ^= 1; });
        }
        byte[] signature = signature(METADATA, JAR);
        rejectSecurity(archive(METADATA, new byte[]{5, 4, 3, 2, 1}, signature, false, false));
        rejectSecurity(archive((new String(METADATA, StandardCharsets.UTF_8) + " ").getBytes(StandardCharsets.UTF_8),
                JAR, signature, false, false));
        signature[0] ^= 1;
        var failure = assertThrows(Exception.class,
                () -> PluginPackages.verify(archive(METADATA, JAR, signature, false, false), policy));
        assertTrue(failure instanceof SecurityException || failure instanceof GeneralSecurityException);
        for (int length : new int[]{0, 63, 65, 65536}) {
            reject(archive(METADATA, JAR, new byte[length], false, false), "signature length " + length);
        }
    }

    @Test void embeddedKeyMustBeCanonicalAndAuthenticateTheManifestAndJar() throws Exception {
        var names = List.of("manifest.json", "plugin.jar", "signature.ed25519", "publisher-public.der");
        byte[] signature = signature(METADATA, JAR);
        byte[] encoded = key.getPublic().getEncoded();
        byte[] valid = entries(names, List.of(METADATA, JAR, signature, encoded), false, false);
        assertEquals(key.getPublic(), PluginPackages.inspect(valid, null).publisherKey());
        assertArrayEquals(JAR, PluginPackages.verify(valid, policy).jar());
        byte[] wrongKey = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic().getEncoded();
        byte[] wrongPublisher = entries(names, List.of(METADATA, JAR, signature, wrongKey), false, false);
        assertThrows(SecurityException.class, () -> PluginPackages.inspect(wrongPublisher, null));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(wrongPublisher, policy));
        byte[] changedJar = entries(names, List.of(METADATA, new byte[]{0}, signature, encoded), false, false);
        assertThrows(SecurityException.class, () -> PluginPackages.inspect(changedJar, null));
        byte[] changedMetadata = entries(names, List.of(concat(METADATA, new byte[]{' '}), JAR, signature, encoded), false, false);
        assertThrows(SecurityException.class, () -> PluginPackages.inspect(changedMetadata, null));
        byte[] nonCanonical = entries(names, List.of(METADATA, JAR, signature, concat(encoded, new byte[]{0})), false, false);
        assertThrows(GeneralSecurityException.class, () -> PluginPackages.inspect(nonCanonical, null));
        byte[] oversized = entries(names, List.of(METADATA, JAR, signature, new byte[4097]), false, false);
        assertThrows(IOException.class, () -> PluginPackages.inspect(oversized, null));
        byte[] missing = entries(List.of("manifest.json", "signature.ed25519", "publisher-public.der"),
                List.of(METADATA, signature, encoded), false, false);
        assertThrows(IOException.class, () -> PluginPackages.inspect(missing, null));
    }

    @Test void boundsExpansionEvenWhenTheCentralDirectoryAndDescriptorLieAboutSize() throws Exception {
        for (int index : new int[]{0, 1}) {
            int limit = index == 0 ? 65536 : 16 * 1024 * 1024;
            byte[] large = new byte[limit + 1];
            byte[] archive = archive(index == 0 ? large : METADATA, index == 1 ? large : JAR, new byte[64], false, false);
            reject(archive, "advertised expansion limit " + index);
            int cen = records(archive, 0x02014b50).get(index);
            int loc = u32(archive, cen + 42);
            int descriptor = loc + 30 + u16(archive, loc + 26) + u32(archive, cen + 20);
            put32(archive, cen + 24, limit);
            put32(archive, descriptor + 12, limit);
            reject(archive, "actual expansion limit " + index);
        }
    }

    @Test void rejectsSignedMalformedMetadataAndUnsupportedApiVersions() throws Exception {
        String json = new String(METADATA, StandardCharsets.UTF_8);
        var attacks = new ArrayList<String>();
        for (String value : List.of("0", "3", "-1", "1.0", "1e0", "2147483648", "\"1\"", "true", "null", "[]", "{}")) {
            attacks.add(json.replace("\"apiVersion\":1", "\"apiVersion\":" + value));
        }
        attacks.add(json.replace("\"version\":", "\"id\":\"other.tools\",\"version\":"));
        attacks.add(json.replace("\"version\":", "\"\\u0069d\":\"other.tools\",\"version\":"));
        attacks.add(json.replace("\"commands\"", "\"commands\",\"commands\""));
        attacks.add(json.replace("\"commands\"", "\"filesystem.all\""));
        attacks.add(json.replace("\"commands\"", "null"));
        attacks.add(json.replace("\"version\":\"1.0\"", "\"version\":\"\\ud800\""));
        attacks.add(json.replace("\"version\":\"1.0\"", "\"version\":\"a\\u202eb\""));
        attacks.add(json.replace("\"version\":\"1.0\"", "\"version\":\"a\\u0000b\""));
        attacks.add(json.replace("\"id\":\"example.tools\"", "\"id\":\"../escape\""));
        attacks.add(json.substring(0, json.length() - 1) + ",\"extra\":0}");
        attacks.add(json + "{}");
        attacks.add("/*comment*/" + json);
        attacks.add(json.replace("\"permissions\":[\"commands\"]", "\"permissions\":" + "[".repeat(40) + "0" + "]".repeat(40)));
        for (String attack : attacks) {
            byte[] metadata = attack.getBytes(StandardCharsets.UTF_8);
            reject(archive(metadata, JAR, signature(metadata, JAR), false, false), "signed metadata " + attack);
        }
        for (byte[] metadata : List.of(new byte[]{(byte) 0xff}, new byte[]{(byte) 0xc0, (byte) 0xaf},
                new byte[]{(byte) 0xed, (byte) 0xa0, (byte) 0x80}, new byte[65537])) {
            reject(archive(metadata, JAR, new byte[64], false, false), "invalid UTF-8 or metadata size");
        }
    }

    private void mutate(byte[] original, String label, Consumer<byte[]> mutation) {
        byte[] altered = original.clone();
        mutation.accept(altered);
        reject(altered, label);
    }

    private void reject(byte[] archive, String label) {
        assertThrows(IOException.class, () -> PluginPackages.verify(archive, policy), label);
    }

    private void rejectSecurity(byte[] archive) {
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive, policy));
    }

    private byte[] signature(byte[] metadata, byte[] jar) throws GeneralSecurityException {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(PluginPackages.signaturePayload(metadata, jar));
        return signer.sign();
    }

    private static byte[] archive(byte[] metadata, byte[] jar, byte[] signature, boolean stored, boolean extras) throws IOException {
        return entries(NAMES, List.of(metadata, jar, signature), stored, extras);
    }

    private static byte[] entries(List<String> names, List<byte[]> contents, boolean stored, boolean extras) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            if (extras) zip.setComment("package comment");
            for (int i = 0; i < names.size(); i++) {
                var entry = new ZipEntry(names.get(i));
                entry.setTime(1700000000000L);
                if (extras) { entry.setExtra(new byte[]{(byte) 0xfe, (byte) 0xca, 0, 0}); entry.setComment("entry comment"); }
                if (stored) {
                    var crc = new CRC32(); crc.update(contents.get(i));
                    entry.setMethod(ZipEntry.STORED); entry.setSize(contents.get(i).length); entry.setCrc(crc.getValue());
                }
                zip.putNextEntry(entry); zip.write(contents.get(i)); zip.closeEntry();
            }
        }
        return output.toByteArray();
    }

    private static List<Integer> records(byte[] bytes, int signature) {
        var offsets = new ArrayList<Integer>();
        for (int p = 0; p <= bytes.length - 4; p++) if (u32(bytes, p) == signature) offsets.add(p);
        return offsets;
    }

    private static byte[] withoutDescriptorSignatures(byte[] original) throws IOException {
        List<Integer> local = records(original, 0x04034b50);
        List<Integer> central = records(original, 0x02014b50);
        int end = records(original, 0x06054b50).getFirst();
        var output = new ByteArrayOutputStream();
        var offsets = new ArrayList<Integer>();
        for (int i = 0; i < 3; i++) {
            offsets.add(output.size());
            int start = local.get(i);
            int stop = i + 1 < 3 ? local.get(i + 1) : central.getFirst();
            output.write(original, start, stop - start - 16);
            output.write(original, stop - 12, 12);
        }
        int directory = output.size();
        for (int i = 0; i < 3; i++) {
            int stop = i + 1 < 3 ? central.get(i + 1) : end;
            byte[] entry = Arrays.copyOfRange(original, central.get(i), stop);
            put32(entry, 42, offsets.get(i));
            output.write(entry);
        }
        byte[] terminal = Arrays.copyOfRange(original, end, original.length);
        put32(terminal, 16, directory);
        output.write(terminal);
        return output.toByteArray();
    }

    private static int u16(byte[] b, int p) { return (b[p] & 255) | (b[p + 1] & 255) << 8; }
    private static int u32(byte[] b, int p) { return u16(b, p) | u16(b, p + 2) << 16; }
    private static void put16(byte[] b, int p, int value) { b[p] = (byte) value; b[p + 1] = (byte) (value >>> 8); }
    private static void put32(byte[] b, int p, long value) { put16(b, p, (int) value); put16(b, p + 2, (int) (value >>> 16)); }
    private static byte[] concat(byte[] first, byte[] second) {
        byte[] result = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, result, first.length, second.length);
        return result;
    }
}
