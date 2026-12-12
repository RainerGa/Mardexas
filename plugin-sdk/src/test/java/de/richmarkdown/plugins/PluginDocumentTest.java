/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Set;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentTest {
    private static PluginDocument.Block text(String value) {
        return new PluginDocument.Block(new PluginRenderers.Block(0,
                List.of(new PluginRenderers.Run(value, false, false, false, false))), null, null);
    }
    @Test void documentBudgetsAreAggregateAcrossObjectKindsAndCopiesAreImmutable() {
        var pixels = new DocumentImageEdit.Pixels(256, 256, Base64.getEncoder().encodeToString(new byte[256 * 256 * 4]));
        var image = new PluginDocument.Block(null, pixels, null);
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument(List.of(image, image)));
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument.Block(null, pixels, new DocumentTable(
                List.of(List.of(new DocumentTable.Cell("cell", DocumentTable.Alignment.LEFT))))));
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument(List.of(text("😀".repeat(16384)), text("x"))));
        var blocks = new java.util.ArrayList<>(List.of(text("日本語 😀"), image));
        var document = new PluginDocument(blocks); blocks.clear(); assertEquals(2, document.blocks().size());
        assertTrue(document.mutationPermissions().containsAll(Set.of("document.images", "document.edit", "document.format", "document.paragraphs")));
        var cells = List.of(new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT, List.of(), List.of(new DocumentLinks.Span(0, 1, "https://example.org"))));
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument(List.of(new PluginDocument.Block(null, null, new DocumentTable(List.of(cells))))));
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument.Result(false, document));
        assertThrows(IllegalArgumentException.class, () -> new PluginDocument.Result(true, null));
    }
    @Test void legacyMaximumBlockAndByteResultsRemainRepresentable() {
        var legacy = new PluginRenderers.Result(true, java.util.Collections.nCopies(256, text("").paragraph()));
        assertEquals(256, PluginDocument.from(legacy).document().blocks().size());
        assertEquals(65536, PluginDocument.from(new PluginRenderers.Result(true, List.of(text("x".repeat(65536)).paragraph())))
                .document().blocks().getFirst().paragraph().runs().getFirst().text().length());
        assertNull(PluginDocument.from(new PluginRenderers.Result(false, List.of())).document());
    }
    @Test void binaryPayloadsAreCanonicalBoundedAndDirectionSpecific() {
        byte[] binary = {(byte) 0xff, 0, (byte) 0x80};
        String encoded = Base64.getEncoder().encodeToString(binary);
        var request = new PluginBinaryFiles.Request("doc", "binary", PluginFileFormats.Direction.IMPORT, "", encoded);
        assertArrayEquals(binary, Base64.getDecoder().decode(request.data()));
        for (String invalid : List.of("/w", "/x==", "data:xxx", " ", Base64.getEncoder().encodeToString(new byte[65537]))) {
            assertThrows(IllegalArgumentException.class, () -> new PluginBinaryFiles.Content(null, invalid));
        }
        var imported = new PluginBinaryFiles.Content(new PluginDocument(List.of()), "");
        assertDoesNotThrow(() -> imported.validateDirection(PluginFileFormats.Direction.IMPORT));
        assertThrows(IllegalArgumentException.class, () -> imported.validateDirection(PluginFileFormats.Direction.EXPORT));
        assertThrows(IllegalArgumentException.class, () -> new PluginBinaryFiles.Content(null, "").validateDirection(PluginFileFormats.Direction.IMPORT));
        assertThrows(IllegalArgumentException.class, () -> new PluginBinaryFiles.Request("doc", "binary", PluginFileFormats.Direction.EXPORT, "source", encoded));
    }
    @Test void richGrantRequiresSignedRevisionFour() throws Exception {
        String manifest = "{\"id\":\"example.rich\",\"version\":\"1\",\"apiVersion\":1,\"publisher\":\"test\",\"entryPoint\":\"example.Rich\",\"permissions\":[\"content.rich\"],\"minimumApiRevision\":";
        for (int revision = 1; revision <= 3; revision++) {
            byte[] bytes = (manifest + revision + "}").getBytes(java.nio.charset.StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(bytes));
        }
        assertEquals(Set.of("content.rich"), PluginPackages.readManifest((manifest + "4}").getBytes(java.nio.charset.StandardCharsets.UTF_8)).permissions());
    }
}
