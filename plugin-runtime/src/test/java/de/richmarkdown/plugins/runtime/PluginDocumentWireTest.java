/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentWireTest {
    @Test void requestIdentifiersAndRevisionsHaveDistinctCanonicalRanges() throws Exception {
        var frame = new com.google.gson.JsonObject();
        assertThrows(java.io.IOException.class, () -> PluginWire.id(frame));
        assertThrows(java.io.IOException.class, () -> PluginWire.revision(null));
        for (String token : List.of("null", "false", "[]", "{}", "\"1\"", "-1", "1.0", "1e2")) {
            var value = JsonParser.parseString(token);
            frame.add("id", value);
            assertThrows(java.io.IOException.class, () -> PluginWire.id(frame), token);
            assertThrows(java.io.IOException.class, () -> PluginWire.revision(value), token);
        }
        frame.addProperty("id", 0);
        assertThrows(java.io.IOException.class, () -> PluginWire.id(frame));
        assertEquals(0, PluginWire.revision(frame.get("id")));
        frame.addProperty("id", 999_999_999_999_999L);
        assertEquals(999_999_999_999_999L, PluginWire.id(frame));
        frame.addProperty("id", 999_999_999_999_999_999L);
        assertThrows(java.io.IOException.class, () -> PluginWire.id(frame));
        assertEquals(999_999_999_999_999_999L, PluginWire.revision(frame.get("id")));
        assertThrows(java.io.IOException.class, () -> PluginWire.revision(JsonParser.parseString("1000000000000000000")));
    }

    @Test void unhandledDocumentsAndOversizedBlockListsAreDistinguished() throws Exception {
        var result = new PluginDocument.Result(false, null);
        assertEquals(result, PluginWire.documentResult(PluginWire.JSON.toJsonTree(result)));
        var document = new com.google.gson.JsonObject();
        document.add("blocks", PluginWire.JSON.toJsonTree(java.util.Collections.nCopies(257, null)));
        assertThrows(java.io.IOException.class, () -> PluginWire.document(document));
    }

    @Test void paragraphBlocksPreserveInlineFormattingAndRejectForeignFields() throws Exception {
        var paragraph = new PluginRenderers.Block(2,
                List.of(new PluginRenderers.Run("Grüße 😀", true, false, true, false)));
        var document = new PluginDocument(List.of(new PluginDocument.Block(paragraph, null, null)));
        var json = PluginWire.JSON.toJsonTree(document);
        assertEquals(document, PluginWire.document(json));
        var block = json.getAsJsonObject().getAsJsonArray("blocks").get(0).getAsJsonObject();
        block.getAsJsonObject("paragraph").addProperty("html", "unexpected");
        assertThrows(java.io.IOException.class, () -> PluginWire.document(json));
    }

    @Test void rangeIndicesRejectOverflowAndNonCanonicalNumbers() throws Exception {
        assertEquals(Integer.MAX_VALUE, PluginWire.index(JsonParser.parseString("2147483647")));
        for (String invalid : List.of("2147483648", "-1", "1.0", "1e2", "null", "true", "\"1\"", "[]")) {
            assertThrows(java.io.IOException.class, () -> PluginWire.index(JsonParser.parseString(invalid)), invalid);
        }
        assertThrows(java.io.IOException.class, () -> PluginWire.index(null));
    }

    @Test void typedObjectsRoundTripWithoutGenericDeserializationBypasses() throws Exception {
        var table = new DocumentTable(List.of(List.of(new DocumentTable.Cell("Grüße 😀", DocumentTable.Alignment.CENTER))));
        var document = new PluginDocument(List.of(new PluginDocument.Block(null, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), null),
                new PluginDocument.Block(null, null, table)));
        var result = new PluginDocument.Result(true, document);
        var tree = PluginWire.JSON.toJsonTree(result);
        assertEquals(result, PluginWire.documentResult(tree));
        assertThrows(Exception.class, () -> PluginWire.documentResult(JsonParser.parseString(tree.toString().replace("\"width\":1", "\"width\":1.0"))));
        assertThrows(Exception.class, () -> PluginWire.documentResult(JsonParser.parseString(tree.toString().replace("\"rgba\":", "\"url\":\"file:///private\",\"rgba\":"))));
        assertThrows(Exception.class, () -> PluginWire.documentResult(JsonParser.parseString(tree.toString().replace("\"handled\":true", "\"handled\":\"true\""))));
        assertThrows(Exception.class, () -> PluginWire.documentResult(JsonParser.parseString(tree.toString().replace("\"alignment\":\"CENTER\"", "\"alignment\":\"CENTER\",\"html\":\"x\""))));
        var request = new PluginBinaryFiles.Request("doc", "binary", PluginFileFormats.Direction.IMPORT, "", "/wA=");
        assertEquals(request, PluginWire.binaryRequest(PluginWire.JSON.toJsonTree(request)));
        var content = new PluginBinaryFiles.Content(document, "");
        assertEquals(content, PluginWire.binaryContent(PluginWire.JSON.toJsonTree(content)));
        assertThrows(Exception.class, () -> PluginWire.binaryContent(JsonParser.parseString("{\"document\":null,\"data\":12}")));
    }
}
