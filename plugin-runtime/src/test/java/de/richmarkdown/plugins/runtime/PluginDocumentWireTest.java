/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentWireTest {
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
