/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginStructureWireTest {
    private final DocumentTableEdit request = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT,
            new DocumentTable(List.of(List.of(new DocumentTable.Cell("😀", DocumentTable.Alignment.CENTER)))));
    @Test void roundTripsAllTypedContracts() throws Exception {
        assertEquals(request, PluginWire.tableEdit(PluginWire.JSON.toJsonTree(request)));
        var removed = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.REMOVE, null);
        assertEquals(removed, PluginWire.tableEdit(PluginWire.JSON.toJsonTree(removed)));
        var position = new DocumentPosition("doc", 3, 0);
        assertEquals(position, PluginWire.position(PluginWire.JSON.toJsonTree(position)));
        var structure = new DocumentStructure.Query("doc", 3, 0, 256);
        assertEquals(structure, PluginWire.structure(PluginWire.JSON.toJsonTree(structure)));
    }
    @Test void richCellsRoundTripAndOldPlainWirePayloadRemainsAccepted() throws Exception {
        var cell = new DocumentTable.Cell("abc", DocumentTable.Alignment.LEFT,
                List.of(new DocumentFormatting.Span(0, 3, true, null, null, null)),
                List.of(new DocumentLinks.Span(0, 3, "https://example.org")));
        var rich = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT, new DocumentTable(List.of(List.of(cell))));
        assertEquals(rich, PluginWire.tableEdit(PluginWire.JSON.toJsonTree(rich)));
        var legacy = PluginWire.JSON.toJsonTree(request).getAsJsonObject();
        var first = legacy.getAsJsonObject("table").getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsJsonObject();
        first.remove("formatting"); first.remove("links");
        assertEquals(request, PluginWire.tableEdit(legacy));
        var query = new DocumentObjects.Query("doc", 3, 0, 64);
        assertEquals(query, PluginWire.objects(PluginWire.JSON.toJsonTree(query)));
    }
    @Test void richNestedValuesCannotCoerceFlagsStylesOrLinks() {
        var cell = new DocumentTable.Cell("abc", DocumentTable.Alignment.LEFT,
                List.of(new DocumentFormatting.Span(0, 3, true, null, null, null)),
                List.of(new DocumentLinks.Span(0, 3, "https://example.org")));
        var rich = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT, new DocumentTable(List.of(List.of(cell))));
        for (String attack : List.of("flag", "range", "url", "extra", "missing", "count")) {
            var json = PluginWire.JSON.toJsonTree(rich).getAsJsonObject();
            var value = json.getAsJsonObject("table").getAsJsonArray("rows").get(0).getAsJsonArray().get(0).getAsJsonObject();
            var formats = value.getAsJsonArray("formatting");
            switch (attack) {
                case "flag" -> formats.get(0).getAsJsonObject().addProperty("bold", "true");
                case "range" -> formats.get(0).getAsJsonObject().addProperty("end", 1.5);
                case "url" -> value.getAsJsonArray("links").get(0).getAsJsonObject().addProperty("target", "javascript:alert(1)");
                case "extra" -> formats.get(0).getAsJsonObject().addProperty("renderer", "code");
                case "missing" -> value.remove("links");
                case "count" -> { for (int i = 0; i < 512; i++) formats.add(formats.get(0).deepCopy()); }
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.tableEdit(json), attack);
        }
        for (String field : List.of("documentId", "revision", "start", "limit")) {
            var query = PluginWire.JSON.toJsonTree(new DocumentObjects.Query("doc", 3, 0, 64)).getAsJsonObject();
            if (field.equals("documentId")) query.addProperty(field, 3); else query.addProperty(field, "3");
            assertThrows(Exception.class, () -> PluginWire.objects(query));
        }
    }
    @Test void maximumEscapedObjectPageFitsOneProtocolFrame() throws Exception {
        var entries = java.util.stream.IntStream.range(0, 64).mapToObj(i -> new DocumentObjects.Entry(i, i + 1,
                DocumentObjects.Kind.BLOCK, -1, -1, "<".repeat(512), true, "<".repeat(512), true)).toList();
        var response = PluginWire.response(1, new DocumentObjects("doc", 3, 64, 0, 64, false, false, entries));
        var output = new java.io.ByteArrayOutputStream(); JsonFrames.write(output, response);
        assertTrue(output.size() < JsonFrames.MAX_BYTES);
    }
    @Test void maximumEscapedRichTableFitsRequestAndResponseFrames() throws Exception {
        var style = new DocumentFormatting.Style("<".repeat(64), 22.0, DocumentFormatting.Weight.SEMI_BOLD, null, null, null);
        var rich = new DocumentTable.Cell("<".repeat(8), DocumentTable.Alignment.LEFT,
                List.of(new DocumentFormatting.Span(0, 8, null, true, true, true, style)), List.of());
        var plain = new DocumentTable.Cell("<".repeat(8), DocumentTable.Alignment.LEFT);
        var rows = new java.util.ArrayList<List<DocumentTable.Cell>>();
        for (int r = 0; r < 64; r++) rows.add(java.util.Collections.nCopies(64, r < 8 ? rich : plain));
        var table = new DocumentTable(rows);
        var edit = new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT, table);
        int length = 32768 + 4095;
        for (var frame : List.of(PluginWire.request(1, "document.tables", edit),
                PluginWire.response(2, new DocumentTable.Snapshot("doc", 3, 0, 0, length, table, false)))) {
            var output = new java.io.ByteArrayOutputStream(); JsonFrames.write(output, frame);
            assertTrue(output.size() < JsonFrames.MAX_BYTES);
        }
    }
    @Test void rejectsTableCoercionsMarkersInvalidShapesAndUnknownFields() {
        for (String attack : List.of("id", "revision", "caret", "operation", "text", "alignment", "extra", "missing", "cellExtra",
                "tableExtra", "height", "width", "ragged", "cellLength", "totalLength", "marker", "unicode", "payload")) {
            var json = PluginWire.JSON.toJsonTree(request).getAsJsonObject();
            var table = json.getAsJsonObject("table"); var rows = table.getAsJsonArray("rows");
            var row = rows.get(0).getAsJsonArray(); var cell = row.get(0).getAsJsonObject();
            switch (attack) {
                case "id" -> json.addProperty("documentId", 3);
                case "revision" -> json.addProperty("revision", "3");
                case "caret" -> json.addProperty("position", 1.5);
                case "operation" -> json.addProperty("operation", "EXECUTE");
                case "text" -> cell.addProperty("text", 5);
                case "alignment" -> cell.addProperty("alignment", "UNKNOWN");
                case "extra" -> json.addProperty("path", "file:/secret");
                case "missing" -> json.remove("table");
                case "cellExtra" -> cell.addProperty("url", "file:/secret");
                case "tableExtra" -> table.addProperty("css", "url(file:/secret)");
                case "height" -> { for (int i = 0; i < 64; i++) rows.add(row.deepCopy()); }
                case "width" -> { for (int i = 0; i < 64; i++) row.add(cell.deepCopy()); }
                case "ragged" -> { var copy = row.deepCopy(); copy.add(cell.deepCopy()); rows.add(copy); }
                case "cellLength" -> cell.addProperty("text", "x".repeat(4097));
                case "totalLength" -> { cell.addProperty("text", "x".repeat(4096)); for (int i = 0; i < 8; i++) row.add(cell.deepCopy()); }
                case "marker" -> cell.addProperty("text", "\ufeff@block\ufeff");
                case "unicode" -> cell.addProperty("text", "\ud800");
                case "payload" -> json.addProperty("operation", "REMOVE");
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.tableEdit(json), attack);
        }
    }
    @Test void rejectsStructureAndTableReadCoercionsBeforeHostDispatch() {
        for (String field : List.of("documentId", "revision", "start", "limit")) {
            var query = PluginWire.JSON.toJsonTree(new DocumentStructure.Query("doc", 3, 0, 256)).getAsJsonObject();
            if (field.equals("documentId")) query.addProperty(field, 3); else query.addProperty(field, "3");
            assertThrows(Exception.class, () -> PluginWire.structure(query));
        }
        var query = PluginWire.JSON.toJsonTree(new DocumentPosition("doc", 3, 0)).getAsJsonObject();
        query.addProperty("position", true);
        assertThrows(Exception.class, () -> PluginWire.position(query));
    }
}
