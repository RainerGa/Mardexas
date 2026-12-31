/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceNativeTest {
    private static final WorkspaceAutomation.Reference TARGET = new WorkspaceAutomation.Reference("doc", 2);

    private static WorkspaceNative.Edit edit(WorkspaceNative.Kind kind, String json) {
        return new WorkspaceNative.Edit(kind, JsonParser.parseString(json).getAsJsonObject(), 0, 20);
    }

    @Test void decodesTypedOperationsAndCollectsPermissions() {
        var format = edit(WorkspaceNative.Kind.FORMAT, """
                {"spans":[{"start":0,"end":2,"bold":true}]}
                """);
        assertInstanceOf(DocumentFormatting.class, format.decode(TARGET));
        assertEquals(Set.of("document.format"), format.requiredPermissions(TARGET));
        var table = edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"SORT","columns":[1],"numeric":true}
                """);
        assertEquals(WorkspaceNative.TableAction.SORT,
                assertInstanceOf(WorkspaceNative.TableTransform.class, table.decode(TARGET)).operation());
        assertEquals(Set.of("document.tables"), table.requiredPermissions(TARGET));
        var compound = edit(WorkspaceNative.Kind.COMPOUND, """
                {"operations":[{"kind":"FORMAT","payload":{"spans":[{"start":0,"end":2,"bold":true}]},"scopeStart":0,"scopeEnd":20},
                {"kind":"CHAPTER_MOVE","payload":{"position":0,"direction":1},"scopeStart":0,"scopeEnd":20}]}
                """);
        assertEquals(Set.of("document.format", "document.paragraphs"), compound.requiredPermissions(TARGET));
        var change = new WorkspaceAutomation.Change(TARGET, List.of(), List.of(), null, null, compound);
        var request = new WorkspaceAutomation.Request("origin", WorkspaceAutomation.Operation.APPLY,
                null, 0, 0, List.of(TARGET), List.of(change), "");
        assertTrue(request.requiredPermissions().containsAll(Set.of("workspace.automation.edit", "document.format", "document.paragraphs")));
    }

    @Test void nativePayloadsBindToTheTargetRevisionAndRequireTheirOwnGrants() {
        var links = edit(WorkspaceNative.Kind.LINKS, """
                {"spans":[{"start":1,"end":2,"target":"https://example.org"}]}
                """);
        assertEquals(new DocumentLinks("doc", 2, List.of(new DocumentLinks.Span(1, 2, "https://example.org"))), links.decode(TARGET));
        assertEquals(Set.of("document.links"), links.requiredPermissions(TARGET));
        var table = edit(WorkspaceNative.Kind.TABLE, """
                {"position":1,"operation":"REMOVE","table":null}
                """);
        assertEquals(new DocumentTableEdit("doc", 2, 1, DocumentTableEdit.Operation.REMOVE, null), table.decode(TARGET));
        assertEquals(Set.of("document.tables"), table.requiredPermissions(TARGET));
        var block = edit(WorkspaceNative.Kind.BLOCK, """
                {"start":1,"end":2,"content":null}
                """);
        assertEquals(new DocumentBlockEdit("doc", 2, 1, 2, null), block.decode(TARGET));
        assertEquals(Set.of("document.blocks"), block.requiredPermissions(TARGET));
        var image = edit(WorkspaceNative.Kind.IMAGE, """
                {"start":1,"end":2,"image":null}
                """);
        assertEquals(new DocumentImageEdit("doc", 2, 1, 2, null), image.decode(TARGET));
        assertEquals(Set.of("document.images"), image.requiredPermissions(TARGET));
        var field = edit(WorkspaceNative.Kind.FIELD, """
                {"start":1,"end":2,"operation":"REMOVE","field":null}
                """);
        var query = new DocumentModelV2.Query("doc", 2);
        assertEquals(new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.REMOVE, 1, 2, null), field.decode(TARGET));
        assertEquals(Set.of("document.fields"), field.requiredPermissions(TARGET));
        for (var removal : List.of(table, block, image, field)) {
            var payload = removal.payload();
            payload.entrySet().removeIf(entry -> entry.getValue().isJsonNull());
            var implicit = new WorkspaceNative.Edit(removal.kind(), payload, 0, 20);
            assertThrows(IllegalArgumentException.class, () -> implicit.decode(TARGET));
        }
    }

    @Test void modelPayloadsPreserveTypedValuesAndCannotOverrideTheWorkspaceQuery() {
        var query = new DocumentModelV2.Query("doc", 2);
        var layout = edit(WorkspaceNative.Kind.LAYOUT, """
                {"layout":{"page":{"size":"A4","orientation":"PORTRAIT","top":72,"right":72,"bottom":72,"left":72},
                "headersFooters":[]}}
                """);
        var page = new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72);
        var expected = new DocumentModelV2.Layout(page, List.of());
        assertEquals(new DocumentModelV2.LayoutEdit(query, expected), layout.decode(TARGET));
        assertEquals(Set.of("document.layout"), layout.requiredPermissions(TARGET));
        var metadata = edit(WorkspaceNative.Kind.METADATA, """
                {"properties":{"title":"Notes"}}
                """);
        assertEquals(new DocumentModelV2.MetadataEdit(query, java.util.Map.of("title", "Notes")), metadata.decode(TARGET));
        assertEquals(Set.of("document.metadata"), metadata.requiredPermissions(TARGET));
        var annotations = edit(WorkspaceNative.Kind.ANNOTATIONS, """
                {"annotations":[{"id":"note","start":1,"end":2,"kind":"COMMENT","text":"Review","tags":{}}]}
                """);
        var annotation = new DocumentModelV2.Annotation("note", 1, 2, "COMMENT", "Review", java.util.Map.of());
        assertEquals(new DocumentModelV2.AnnotationsEdit(query, List.of(annotation)), annotations.decode(TARGET));
        assertEquals(Set.of("document.annotations"), annotations.requiredPermissions(TARGET));
        var model = edit(WorkspaceNative.Kind.MODEL, """
                {"mode":"REPLACE_DOCUMENT","start":0,"end":2,"model":{"rawText":"","runs":[],"caretPosition":0,
                "layout":{"page":{"size":"A4","orientation":"PORTRAIT","top":72,"right":72,"bottom":72,"left":72},
                "headersFooters":[]},"fields":[],"metadata":{},"annotations":[],"tableWidths":[]}}
                """);
        var empty = new DocumentModelV2.Model("", List.of(), 0, expected, List.of(), java.util.Map.of(), List.of(), List.of());
        assertEquals(new DocumentModelV2.Transaction("doc", 2, DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 2, empty),
                model.decode(TARGET));
        assertEquals(Set.of("document.model.import"), model.requiredPermissions(TARGET));
        for (var request : List.of(layout, metadata, annotations, model)) {
            var payload = request.payload();
            payload.add("query", new com.google.gson.JsonObject());
            assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Edit(request.kind(), payload, 0, 20));
        }
    }

    @Test void rejectsImplicitRemovalIdentityAndInvalidScope() {
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.BLOCK, "{\"start\":1,\"end\":2}").decode(TARGET));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.FORMAT, "{\"documentId\":\"foreign\"}"));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.CHAPTER_MOVE, "{\"position\":0,\"direction\":0}").decode(TARGET));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"TRANSPOSE"}
                """).requireRange(19, 21));
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.TABLE_TRANSFORM, """
                {"position":0,"operation":"REMOVE_ROW"}
                """).decode(TARGET));
    }

    @Test void allTableActionsRequireTheirExplicitArguments() {
        for (var action : WorkspaceNative.TableAction.values()) {
            List<String> fields = switch (action) {
                case SORT, DUPLICATE_COLUMN, INSERT_COLUMN, REMOVE_COLUMN -> List.of("column");
                case DUPLICATE_ROW, SPLIT, INSERT_ROW, REMOVE_ROW -> List.of("row");
                case MOVE_ROW -> List.of("row", "to");
                case MOVE_COLUMN -> List.of("column", "to");
                case CLEAR_CELL -> List.of("row", "column");
                case SET_CELL -> List.of("row", "column", "text");
                case ALIGN_CELL -> List.of("row", "column", "alignment");
                case PASTE -> List.of("row", "column", "cells");
                case CALCULATE -> List.of("column", "calculation", "destinationRow", "destinationColumn");
                case TRANSPOSE, JOIN_NEXT -> List.of();
            };
            var payload = JsonParser.parseString("""
                    {"position":2,"row":1,"column":3,"to":4,"text":"a|b","alignment":"CENTER",
                    "cells":[["A","B"]],"calculation":"SUM","destinationRow":3,"destinationColumn":4}
                    """).getAsJsonObject();
            payload.addProperty("operation", action.name());
            var request = new WorkspaceNative.Edit(WorkspaceNative.Kind.TABLE_TRANSFORM, payload, 0, 20);
            var transform = assertInstanceOf(WorkspaceNative.TableTransform.class, request.decode(TARGET));
            assertEquals(action, transform.operation());
            assertEquals(Set.of("document.tables"), request.requiredPermissions(TARGET));
            assertEquals(List.of(List.of("A", "B")), transform.cells());
            assertThrows(UnsupportedOperationException.class, () -> transform.cells().getFirst().clear());
            for (var field : fields) {
                var incomplete = payload.deepCopy();
                incomplete.remove(field);
                var invalid = new WorkspaceNative.Edit(WorkspaceNative.Kind.TABLE_TRANSFORM, incomplete, 0, 20);
                assertThrows(IllegalArgumentException.class, () -> invalid.decode(TARGET), action + " " + field);
            }
        }
        assertThrows(IllegalArgumentException.class, () -> edit(WorkspaceNative.Kind.TABLE_TRANSFORM,
                """
                {"position":0,"operation":"SORT","columns":[]}
                """).decode(TARGET));
    }

    @Test void invalidCoordinatesAndOverlongTablesAreRejectedBeforeExecution() {
        for (String field : List.of("position", "row", "column", "to", "destinationRow", "destinationColumn")) {
            var payload = JsonParser.parseString("""
                    {"position":0,"operation":"TRANSPOSE"}
                    """).getAsJsonObject();
            payload.addProperty(field, -1);
            var invalid = new WorkspaceNative.Edit(WorkspaceNative.Kind.TABLE_TRANSFORM, payload, 0, 20);
            assertThrows(IllegalArgumentException.class, () -> invalid.decode(TARGET), field);
        }
        var values = java.util.Collections.nCopies(65, "X");
        for (var cells : List.of(List.of(values), java.util.Collections.nCopies(65, List.of("x")))) {
            assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.TableTransform(0,
                    WorkspaceNative.TableAction.PASTE, 0, 0, 0, null, false, false, null, null, cells,
                    null, false, 0, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.TableTransform(0,
                WorkspaceNative.TableAction.SET_CELL, 0, 0, 0, null, false, false, null, "x".repeat(8193),
                null, null, false, 0, 0));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.TableTransform(0,
                WorkspaceNative.TableAction.SORT, 0, 0, 0, java.util.Collections.nCopies(65, 1),
                false, false, null, null, null, null, false, 0, 0));
    }

    @Test void nativeEditsProtectScopeAndPayloadAcrossCopies() {
        var json = JsonParser.parseString("""
                {"position":2,"direction":-1}
                """).getAsJsonObject();
        var move = new WorkspaceNative.Edit(WorkspaceNative.Kind.CHAPTER_MOVE, json, 2, 8);
        json.remove("direction");
        move.payload().remove("position");
        assertEquals(new WorkspaceNative.ChapterMove(2, -1), move.decode(TARGET));
        move.requireRange(2, 8);
        assertThrows(IllegalArgumentException.class, () -> move.requireRange(1, 8));
        assertThrows(IllegalArgumentException.class, () -> move.requireRange(8, 2));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Edit(move.kind(), json, -1, 2));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Edit(move.kind(), json, 2, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Compound(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Compound(
                java.util.Collections.nCopies(33, move)));
        assertThrows(IllegalArgumentException.class, () -> new WorkspaceNative.Compound(List.of(
                edit(WorkspaceNative.Kind.COMPOUND, "{}"))));
        for (String key : List.of("documentId", "revision", "query")) {
            assertThrows(IllegalArgumentException.class, () -> edit(move.kind(), "{\"" + key + "\":null}"));
        }
    }
}
