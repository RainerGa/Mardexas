/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.features.tables.TableDocuments;
import de.richmarkdown.markdown.MarkdownParser;
import de.richmarkdown.plugins.DocumentModelV2;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.WorkspaceNative;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceNativeDocumentsTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    private static Document edit(Document source, WorkspaceNative.Kind kind, String payload) {
        return edit(source, kind, JsonParser.parseString(payload).getAsJsonObject(), 0, source.getText().length());
    }

    private static Document edit(Document source, WorkspaceNative.Kind kind, JsonObject payload, int start, int end) {
        return WorkspaceNativeDocuments.edit(source, new DocumentSnapshot("doc", 1, source.getText(), false),
                new WorkspaceNative.Edit(kind, payload, start, end), "example.plugin");
    }

    private static com.google.gson.JsonElement inspect(Document source, WorkspaceNative.Inspection kind, int start, int end) {
        return WorkspaceNativeDocuments.inspect(source, new DocumentSnapshot("doc", 1, source.getText(), false),
                kind, start, end);
    }

    @Test void formatsLinksBlocksImagesFieldsAndPreservesScope() throws Exception {
        FxTestUtil.runAndWait(() -> {
            var source = new Document("Hello world");
            var styled = edit(source, WorkspaceNative.Kind.FORMAT, """
                    {"spans":[{"start":0,"end":5,"bold":true,"italic":true}]}
                    """);
            assertEquals("BOLD", inspect(styled, WorkspaceNative.Inspection.FORMATTING, 0, 5)
                    .getAsJsonObject().getAsJsonArray("runs").get(0).getAsJsonObject().get("weight").getAsString());
            assertThrows(IllegalArgumentException.class, () -> edit(source, WorkspaceNative.Kind.FORMAT,
                    JsonParser.parseString("{\"spans\":[{\"start\":0,\"end\":5,\"bold\":true}]}").getAsJsonObject(), 2, 5));
            var linked = edit(styled, WorkspaceNative.Kind.LINKS, """
                    {"spans":[{"start":0,"end":5,"target":"https://example.org"}]}
                    """);
            assertEquals("https://example.org", ((TextDecoration) linked.getDecorations().getFirst().getDecoration()).getURL());
            var block = edit(source, WorkspaceNative.Kind.BLOCK, """
                    {"start":0,"end":0,"content":"@Anna"}
                    """);
            assertTrue(block.getText().contains("@Anna"));
            assertNotNull(inspect(block, WorkspaceNative.Inspection.OBJECTS, 0, 0));
            var image = edit(source, WorkspaceNative.Kind.IMAGE, """
                    {"start":0,"end":0,"image":{"width":1,"height":1,"rgba":"/////w=="}}
                    """);
            assertTrue(image.getDecorations().stream().anyMatch(run -> run.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration));
            var field = edit(source, WorkspaceNative.Kind.FIELD, """
                    {"start":0,"end":0,"operation":"INSERT","field":{"runIndex":0,"type":"VARIABLE","name":"example","pattern":"","locale":"","value":"Value","pluginId":"","fieldType":"","configJson":""}}
                    """);
            assertEquals(1, inspect(field, WorkspaceNative.Inspection.FIELDS, 0, 0).getAsJsonArray().size());
            var removed = edit(field, WorkspaceNative.Kind.FIELD, """
                    {"start":0,"end":5,"operation":"REMOVE","field":null}
                    """);
            assertEquals(source.getText(), removed.getText());
        });
    }

    @Test void editsLayoutMetadataAnnotationsAndModelInCompound() throws Exception {
        FxTestUtil.runAndWait(() -> {
            var source = new Document("Hello world");
            var compound = edit(source, WorkspaceNative.Kind.COMPOUND, """
                    {"operations":[
                      {"kind":"METADATA","scopeStart":0,"scopeEnd":11,"payload":{"properties":{"TITLE":"Title"}}},
                      {"kind":"ANNOTATIONS","scopeStart":0,"scopeEnd":11,"payload":{"annotations":[{"id":"review","start":0,"end":5,"kind":"COMMENT","text":"Check","tags":{}}]}},
                      {"kind":"LAYOUT","scopeStart":0,"scopeEnd":11,"payload":{"layout":{"page":{"size":"LETTER","orientation":"LANDSCAPE","top":10,"right":20,"bottom":30,"left":40},"headersFooters":[]}}}
                    ]}
                    """);
            assertEquals("Title", inspect(compound, WorkspaceNative.Inspection.METADATA, 0, 0).getAsJsonObject().get("TITLE").getAsString());
            assertEquals(1, inspect(compound, WorkspaceNative.Inspection.ANNOTATIONS, 0, 0).getAsJsonArray().size());
            assertEquals("LANDSCAPE", inspect(compound, WorkspaceNative.Inspection.LAYOUT, 0, 0)
                    .getAsJsonObject().getAsJsonObject("page").get("orientation").getAsString());
            var model = PluginModelSnapshots.captureV2(compound, 0);
            var transaction = new DocumentModelV2.Transaction("doc", 1, DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model);
            var json = new GsonBuilder().serializeNulls().create().toJsonTree(transaction).getAsJsonObject();
            json.remove("documentId"); json.remove("revision");
            var restored = edit(source, WorkspaceNative.Kind.MODEL, json, 0, source.getText().length());
            assertEquals(model, PluginModelSnapshots.captureV2(restored, 0));
            assertNotNull(inspect(restored, WorkspaceNative.Inspection.MODEL, 0, 0));
        });
    }

    @Test void tableTransformsRunLocallyAndRetainTheHeader() throws Exception {
        FxTestUtil.runAndWait(() -> {
            var source = new MarkdownParser().parseInto("| Name | Amount |\n| --- | --- |\n| B | 3 |\n| A | 1 |\n\n| Name | Amount |\n| --- | --- |\n| C | 7 |\n");
            var requests = Map.ofEntries(
                    Map.entry("SORT", "\"columns\":[1],\"numeric\":true"),
                    Map.entry("TRANSPOSE", ""),
                    Map.entry("DUPLICATE_ROW", "\"row\":1"),
                    Map.entry("DUPLICATE_COLUMN", "\"column\":1"),
                    Map.entry("MOVE_ROW", "\"row\":1,\"to\":2"),
                    Map.entry("MOVE_COLUMN", "\"column\":1,\"to\":0"),
                    Map.entry("SPLIT", "\"row\":2"),
                    Map.entry("JOIN_NEXT", "\"omitSecondHeader\":true"),
                    Map.entry("SET_CELL", "\"row\":1,\"column\":0,\"text\":\"X\""),
                    Map.entry("CLEAR_CELL", "\"row\":1,\"column\":0"),
                    Map.entry("ALIGN_CELL", "\"row\":1,\"column\":0,\"alignment\":\"CENTER\""),
                    Map.entry("INSERT_ROW", "\"row\":1"),
                    Map.entry("REMOVE_ROW", "\"row\":1"),
                    Map.entry("INSERT_COLUMN", "\"column\":1"),
                    Map.entry("REMOVE_COLUMN", "\"column\":1"),
                    Map.entry("PASTE", "\"row\":1,\"column\":0,\"cells\":[[\"X\"]]"),
                    Map.entry("CALCULATE", "\"column\":1,\"calculation\":\"SUM\",\"destinationRow\":2,\"destinationColumn\":1"));
            assertEquals(WorkspaceNative.TableAction.values().length, requests.size());
            for (var operation : requests.entrySet()) {
                String suffix = operation.getValue().isEmpty() ? "" : "," + operation.getValue();
                var result = edit(source, WorkspaceNative.Kind.TABLE_TRANSFORM,
                        "{\"position\":0,\"operation\":\"" + operation.getKey() + "\"" + suffix + "}");
                assertNotNull(TableDocuments.at(result, 0).orElseThrow(), operation.getKey());
                assertNotEquals(source, result, operation.getKey());
            }
            var sorted = edit(source, WorkspaceNative.Kind.TABLE_TRANSFORM, """
                    {"position":0,"operation":"SORT","columns":[1],"numeric":true}
                    """);
            assertEquals("Name", TableDocuments.at(sorted, 0).orElseThrow().data().rows().getFirst().getFirst().text());
            assertEquals("A", TableDocuments.at(sorted, 0).orElseThrow().data().rows().get(1).getFirst().text());
            assertNotNull(inspect(sorted, WorkspaceNative.Inspection.TABLE, 0, 0));
            var inserted = edit(new Document("Plain"), WorkspaceNative.Kind.TABLE, """
                    {"position":0,"operation":"INSERT","table":{"rows":[[{"text":"Header","alignment":"LEFT","formatting":[],"links":[]}]]}}
                    """);
            assertTrue(TableDocuments.at(inserted, 0).isPresent());
        });
    }

    @Test void chapterMoveIncludesChildrenAndRejectsCrossingScope() throws Exception {
        FxTestUtil.runAndWait(() -> {
            var source = new MarkdownParser().parseInto("# First\n\n## Child\n\nBody\n\n# Second\n\nOther");
            var payload = JsonParser.parseString("{\"position\":0,\"direction\":1}").getAsJsonObject();
            var moved = edit(source, WorkspaceNative.Kind.CHAPTER_MOVE, payload, 0, source.getText().length());
            assertTrue(moved.getText().startsWith("Second"));
            assertTrue(moved.getText().indexOf("First") < moved.getText().indexOf("Child"));
            assertThrows(IllegalArgumentException.class, () -> edit(source, WorkspaceNative.Kind.CHAPTER_MOVE, payload, 0, 5));
        });
    }
}
