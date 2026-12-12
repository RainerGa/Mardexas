/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.ConcurrentModificationException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class PluginContractsTest {
    private final DocumentSnapshot snapshot = new DocumentSnapshot("doc", 7, "a😀bc", false);

    @Test void editsUseJavaPositionsAndOriginalCoordinates() {
        var edit = new DocumentEdit("doc", 7, List.of(new TextEdit(1, 3, "ö"), new TextEdit(4, 5, "!")));
        assertEquals("aöb!", edit.applyTo(snapshot));
    }

    @Test void staleAndReadOnlyEditsFail() {
        var edit = new DocumentEdit("doc", 6, List.of(new TextEdit(0, 1, "")));
        assertThrows(ConcurrentModificationException.class, () -> edit.applyTo(snapshot));
        var current = new DocumentEdit("doc", 7, edit.changes());
        assertThrows(IllegalStateException.class, () -> current.applyTo(new DocumentSnapshot("doc", 7, "abc", true)));
    }

    @Test void unicodeAndRangeValidation() {
        assertThrows(IllegalArgumentException.class, () -> new TextEdit(0, 0, "\uD800"));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEdit("doc", 7,
                List.of(new TextEdit(2, 3, ""))).applyTo(snapshot));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEdit("doc", 7,
                List.of(new TextEdit(0, 99, ""))).applyTo(snapshot));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEdit("doc", 7,
                List.of(new TextEdit(0, 3, ""), new TextEdit(1, 2, ""))));
    }

    @Test void formattingChecksRangesAttributesRevisionAndUnicode() {
        assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Span(0, 0, true, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Span(0, 1, null, null, null, null));
        var formatting = new DocumentFormatting("doc", 7,
                List.of(new DocumentFormatting.Span(1, 3, true, false, null, null)));
        assertDoesNotThrow(() -> formatting.validateAgainst(snapshot));
        assertThrows(ConcurrentModificationException.class, () -> formatting.validateAgainst(new DocumentSnapshot("doc", 8, snapshot.text(), false)));
        assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting("doc", 7,
                List.of(new DocumentFormatting.Span(2, 3, true, null, null, null))).validateAgainst(snapshot));
    }

    @Test void changesAreDefensivelyCopied() {
        var changes = new java.util.ArrayList<>(List.of(new TextEdit(0, 1, "x")));
        var edit = new DocumentEdit("doc", 7, changes);
        changes.clear();
        assertEquals(1, edit.changes().size());
    }

    @Test void boundedSlicesPreserveRevisionAndRejectSplitOrOversizedRanges() {
        var metadata = DocumentSlice.from(snapshot, 0, 0);
        assertEquals(snapshot.revision(), metadata.revision());
        assertEquals(snapshot.text().length(), metadata.totalLength());
        assertEquals("😀", DocumentSlice.from(snapshot, 1, 3).text());
        assertThrows(IllegalArgumentException.class, () -> DocumentSlice.from(snapshot, 2, 2));
        assertThrows(IllegalArgumentException.class, () -> DocumentSlice.from(snapshot, 0, 2));
        assertThrows(IllegalArgumentException.class, () -> DocumentSlice.from(snapshot, 3, 99));
        var large = new DocumentSnapshot("doc", 8, "x".repeat(1024 * 1024), true);
        var last = DocumentSlice.from(large, large.text().length() - DocumentSlice.MAX_TEXT_LENGTH, large.text().length());
        assertEquals(DocumentSlice.MAX_TEXT_LENGTH, last.text().length());
        assertTrue(last.readOnly());
        assertThrows(IllegalArgumentException.class, () -> DocumentSlice.from(large, 0, DocumentSlice.MAX_TEXT_LENGTH + 1));
    }

    @Test void extendedStylesBoundFontColorAndMetadataInputs() {
        assertDoesNotThrow(() -> new DocumentFormatting.Style("Noto Sans", 24.0, DocumentFormatting.Weight.SEMI_BOLD,
                "#102030", "#10203000", "java"));
        for (double size : new double[]{Double.NaN, Double.POSITIVE_INFINITY, 0, 257}) {
            assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Style(null, size, null, null, null, null));
        }
        for (String color : List.of("red", "url(file:/font)", "#12345", "#123456789", "#gg0000")) {
            assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Style(null, null, null, color, null, null));
        }
        for (String family : List.of("", " ", "a".repeat(129), "font\nname", "font\u202ename", "\ud800")) {
            assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Style(family, null, null, null, null, null));
        }
        var weighted = new DocumentFormatting.Style(null, null, DocumentFormatting.Weight.LIGHT, null, null, null);
        assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Span(0, 1, true, null, null, null, weighted));
        assertThrows(IllegalArgumentException.class, () -> new DocumentFormatting.Style(null, null, null, null, null, null));
        assertDoesNotThrow(() -> new DocumentFormatting.Style(null, null, null, null, null, ""));
    }

    @Test void framesRoundTripUtf8() throws Exception {
        var message = new JsonObject();
        message.addProperty("text", "Grüße 😀");
        var output = new ByteArrayOutputStream();
        JsonFrames.write(output, message);
        var input = new ByteArrayInputStream(output.toByteArray());
        assertEquals(message, JsonFrames.read(input));
        assertNull(JsonFrames.read(input));
    }

    @Test void framesRejectOversizedTruncatedAndMalformedInput() throws Exception {
        var oversized = new ByteArrayOutputStream();
        new DataOutputStream(oversized).writeInt(JsonFrames.MAX_BYTES + 1);
        assertThrows(IOException.class, () -> JsonFrames.read(new ByteArrayInputStream(oversized.toByteArray())));
        assertThrows(IOException.class, () -> JsonFrames.read(new ByteArrayInputStream(new byte[]{0, 0, 0, 3, 123})));
        assertThrows(IOException.class, () -> JsonFrames.read(new ByteArrayInputStream(new byte[]{0, 0, 0, 1, (byte) 255})));
    }

    @Test void deepFramesAndDuplicateManifestFieldsFail() throws Exception {
        byte[] json = ("{\"nested\":" + "[".repeat(40) + "0" + "]".repeat(40) + "}").getBytes(StandardCharsets.UTF_8);
        var frame = new ByteArrayOutputStream();
        var output = new DataOutputStream(frame);
        output.writeInt(json.length);
        output.write(json);
        assertThrows(IOException.class, () -> JsonFrames.read(new ByteArrayInputStream(frame.toByteArray())));
        byte[] duplicate = "{\"id\":\"a.plugin\",\"id\":\"b.plugin\"}".getBytes(StandardCharsets.UTF_8);
        assertThrows(IOException.class, () -> PluginPackages.verify(archive(duplicate, new byte[0], new byte[64]),
                new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of())));
    }

    @Test void signedPackageChecksContentAndPolicy() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        byte[] metadata = ("{\"id\":\"demo.format\",\"version\":\"1.0.0\",\"apiVersion\":1,"
                + "\"publisher\":\"admin\",\"entryPoint\":\"demo.Formatter\",\"permissions\":[\"document.read\"]}")
                .getBytes(StandardCharsets.UTF_8);
        byte[] jar = {1, 2, 3};
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(keys.getPrivate());
        signer.update(PluginPackages.signaturePayload(metadata, jar));
        byte[] signature = signer.sign();
        var policy = new PluginPolicy(Map.of("admin", keys.getPublic()), Set.of("demo.format"), Set.of(), Set.of("document.read"));
        var verified = PluginPackages.verify(archive(metadata, jar, signature), policy);
        assertEquals("demo.format", verified.manifest().id());
        verified.jar()[0] = 9;
        assertArrayEquals(jar, verified.jar());
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive(metadata, new byte[]{4}, signature), policy));
        var revoked = new PluginPolicy(policy.publishers(), policy.allowedIds(), Set.of("demo.format"), policy.permissions());
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive(metadata, jar, signature), revoked));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive(metadata, jar, signature),
                new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of())));
    }

    @Test void traversalAndUnexpectedEntriesFailBeforeLoading() throws Exception {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            zip.putNextEntry(new ZipEntry("../plugin.jar"));
            zip.write(1);
            zip.closeEntry();
        }
        assertThrows(IOException.class, () -> PluginPackages.verify(output.toByteArray(),
                new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of())));
    }

    @Test void malformedMetadataAndIncompleteArchivesFailClosed() throws Exception {
        var deny = new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of());
        assertThrows(IOException.class, () -> PluginPackages.verify(new byte[0], deny));
        assertThrows(IOException.class, () -> PluginPackages.verify(archive(new byte[]{(byte) 255}, new byte[0], new byte[64]), deny));
        assertThrows(IOException.class, () -> PluginPackages.verify(archive("{}".getBytes(StandardCharsets.UTF_8), new byte[0], new byte[64]), deny));
        assertThrows(IllegalArgumentException.class, () -> new PluginManifest("demo.plugin", "1", 1,
                "admin", "demo.Plugin", Set.of("filesystem.all")));
    }

    @Test void inputRulesPreferLongestThenPublisherIndependentPluginId() {
        var shortRule = new InputRule("z.plugin", "*", "*");
        var longerRule = new InputRule("b.plugin", "**", "**");
        var winner = new InputRule("a.plugin", "**", "**");
        var rules = new InputRules(List.of(shortRule, longerRule, winner));
        assertEquals(winner, rules.match("prefix**", 8).orElseThrow());
        assertEquals(shortRule, rules.match("*", 1).orElseThrow());
        assertTrue(rules.match("nothing", 7).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new InputRules(List.of(winner, winner)));
        assertThrows(IllegalArgumentException.class, () -> new InputRule("plugin", "a".repeat(33), ""));
    }

    private static byte[] archive(byte[] metadata, byte[] jar, byte[] signature) throws IOException {
        var output = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(output)) {
            for (var entry : Map.of("manifest.json", metadata, "plugin.jar", jar, "signature.ed25519", signature).entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(entry.getValue());
                zip.closeEntry();
            }
        }
        return output.toByteArray();
    }
}
