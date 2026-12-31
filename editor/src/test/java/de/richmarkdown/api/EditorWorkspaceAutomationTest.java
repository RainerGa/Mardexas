/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.plugins.TextEdit;
import de.richmarkdown.plugins.WorkspaceAutomation;
import de.richmarkdown.plugins.WorkspaceNative;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.WorkspaceWindow;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EditorWorkspaceAutomationTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void guardsAcrossWindowsAndCollectiveUndo() throws Exception {
        var first = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var second = FxTestUtil.callAndWait(WorkspaceWindow::new);
        FxTestUtil.runAndWait(() -> { first.show(); second.show(); });
        GuiTestSupport.pulses();
        var a = FxTestUtil.callAndWait(() -> first.activeDocument() == null ? first.newDocument() : first.activeDocument());
        var b = FxTestUtil.callAndWait(() -> second.activeDocument() == null ? second.newDocument() : second.activeDocument());
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            a.getEditor().replaceDocument(new Document("Alpha"));
            b.getEditor().replaceDocument(new Document("Beta"));
        });
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(a.getEditor(), Set.of(WorkspaceAutomation.READ, WorkspaceAutomation.EDIT,
                    "document.edit", "document.read", "document.paragraphs", "document.structure",
                    "workspace.tabs", "host.commands.automation"), _ -> { });
            value.setWorkspace(a, Map.of());
            return value;
        });
        try {
            var list = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "");
            assertEquals(2, list.documents().size());
            FxTestUtil.runAndWait(() -> {
                var excluded = a.getCommandRegistry().ids().stream()
                        .filter(id -> !WorkspaceCommands.allowed(id, "example.plugin")).toList();
                assertTrue(excluded.stream().allMatch(id -> id.equals("plugins.manage") || id.equals("menu.recentFiles.empty")), excluded.toString());
            });
            var target = list.documents().stream().filter(WorkspaceAutomation.OpenDocument::active).findFirst().orElseThrow().reference();
            var source = list.documents().stream().filter(doc -> !doc.active()).findFirst().orElseThrow().reference();
            var slice = query(session, WorkspaceAutomation.Operation.READ_RANGE, source, 1, 3, "");
            assertEquals("et", slice.slice().text());
            assertEquals(4, slice.slice().totalLength());
            assertEquals(1, query(session, WorkspaceAutomation.Operation.STRUCTURE, source, 0, 1, "")
                    .structure().paragraphs().size());
            assertEquals(List.of(new WorkspaceAutomation.Match(1, 3)),
                    query(session, WorkspaceAutomation.Operation.SEARCH, source, 0, 5, "et").matches());
            assertThrows(ExecutionException.class, () -> query(session, WorkspaceAutomation.Operation.SEARCH, source, 5, 1, "e"));
            assertNotNull(query(session, WorkspaceAutomation.Operation.INSPECT, source, 0, 4, "OBJECTS").detail());
            call(session, WorkspaceAutomation.Operation.VERIFY, List.of(source, target), List.of(), "");
            query(session, WorkspaceAutomation.Operation.REVEAL, source, 3, 0, "");
            assertEquals(3, FxTestUtil.callAndWait(() -> b.getEditor().getInternalCaretPosition()));
            query(session, WorkspaceAutomation.Operation.FOCUS, target, 0, 0, "");
            var catalog = session.automateWorkspace(new WorkspaceAutomation.Request(session.documentId(),
                    WorkspaceAutomation.Operation.COMMANDS, target, 0, 0, List.of(), List.of(), ""))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(catalog.commands().stream().anyMatch(command -> command.id().equals("view.zoom")));
            assertFalse(catalog.commands().stream().anyMatch(command -> command.id().equals("plugins.manage")));
            var zoom = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                    target, 0, 0, List.of(), List.of(), "", "view.zoom", "150");
            session.automateWorkspace(zoom).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            assertEquals(150.0, FxTestUtil.callAndWait(() -> a.getZoomController().getZoom()));
            for (var forbidden : List.of("plugins.manage", "file.delete")) {
                var blocked = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                        target, 0, 0, List.of(), List.of(), "", forbidden, "");
                assertThrows(ExecutionException.class, () -> session.automateWorkspace(blocked)
                        .toCompletableFuture().get(5, TimeUnit.SECONDS));
            }

            var aEdit = new WorkspaceAutomation.Change(target, List.of(new TextEdit(0, 5, "A")), List.of());
            var bEdit = new WorkspaceAutomation.Change(source, List.of(new TextEdit(0, 4, "B")), List.of());
            FxTestUtil.runAndWait(() -> b.getEditor().replaceDocument(new Document("Changed")));
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.APPLY,
                    List.of(source), List.of(aEdit), ""));
            assertEquals("Alpha", FxTestUtil.callAndWait(() -> a.getEditor().getDocumentSnapshot().getText()));
            FxTestUtil.runAndWait(() -> b.getEditor().replaceDocument(new Document("Beta")));
            var fresh = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "");
            var current = fresh.documents().stream().filter(doc -> !doc.active()).findFirst().orElseThrow().reference();
            var updated = new WorkspaceAutomation.Change(current, bEdit.text(), List.of());
            var preview = call(session, WorkspaceAutomation.Operation.PREVIEW, List.of(current), List.of(aEdit, updated), "");
            assertEquals(2, preview.detail().getAsJsonArray().size());
            assertEquals("Alpha", FxTestUtil.callAndWait(() -> a.getEditor().getDocumentSnapshot().getText()));
            assertEquals("Beta", FxTestUtil.callAndWait(() -> b.getEditor().getDocumentSnapshot().getText()));
            var changed = call(session, WorkspaceAutomation.Operation.APPLY, List.of(current), List.of(aEdit, updated), "");
            assertEquals("A", FxTestUtil.callAndWait(() -> a.getEditor().getDocumentSnapshot().getText()));
            assertEquals("B", FxTestUtil.callAndWait(() -> b.getEditor().getDocumentSnapshot().getText()));
            call(session, WorkspaceAutomation.Operation.UNDO, List.of(), List.of(), changed.transactionId());
            assertEquals("Alpha", FxTestUtil.callAndWait(() -> a.getEditor().getDocumentSnapshot().getText()));
            assertEquals("Beta", FxTestUtil.callAndWait(() -> b.getEditor().getDocumentSnapshot().getText()));
            FxTestUtil.runAndWait(() -> a.getEditor().setMarkdown("## Heading\n\nOld value"));
            GuiTestSupport.pulses();
            var latest = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "");
            var heading = latest.documents().stream().filter(WorkspaceAutomation.OpenDocument::active).findFirst().orElseThrow();
            var headingChange = new WorkspaceAutomation.Change(heading.reference(), List.of(), List.of(),
                    new WorkspaceAutomation.HeadingChange(2, 1, 0, heading.length()));
            var headingPreview = call(session, WorkspaceAutomation.Operation.PREVIEW, List.of(), List.of(headingChange), "")
                    .detail().getAsJsonArray().get(0).getAsJsonObject();
            assertTrue(headingPreview.get("formatChanged").getAsBoolean());
            assertFalse(headingPreview.get("attributesChanged").getAsBoolean());
            assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource()).startsWith("## Heading"));
            call(session, WorkspaceAutomation.Operation.APPLY, List.of(), List.of(new WorkspaceAutomation.Change(
                    heading.reference(), List.of(), List.of(), new WorkspaceAutomation.HeadingChange(2, 1, 0, heading.length()))), "");
            assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource()).startsWith("# Heading"));
            var literal = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "").documents().stream()
                    .filter(WorkspaceAutomation.OpenDocument::active).findFirst().orElseThrow();
            call(session, WorkspaceAutomation.Operation.APPLY, List.of(), List.of(new WorkspaceAutomation.Change(
                    literal.reference(), List.of(), List.of(), null, new WorkspaceAutomation.LiteralChange("Old", "New", 0, literal.length()))), "");
            assertTrue(FxTestUtil.callAndWait(() -> a.getEditor().getMarkdownSource()).contains("New value"));
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); first.dispose(); second.dispose(); first.hide(); second.hide(); });
        }
    }

    @Test void literalPreviewRespectsUtf16BoundariesAndRejectsOversizedAndReadOnlyBatches() throws Exception {
        var host = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var window = FxTestUtil.callAndWait(() -> {
            host.show();
            var document = host.newDocument();
            document.getEditor().replaceDocument(new Document("😀 end"));
            return document;
        });
        GuiTestSupport.pulses();
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(window.getEditor(), Set.of(WorkspaceAutomation.READ, WorkspaceAutomation.EDIT,
                    "document.edit", "document.read"), _ -> { });
            value.setWorkspace(window, Map.of());
            return value;
        });
        try {
            var target = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "")
                    .documents().getFirst().reference();
            var deniedEdit = new WorkspaceNative.Edit(WorkspaceNative.Kind.METADATA,
                    com.google.gson.JsonParser.parseString("{\"properties\":{\"TITLE\":\"Restricted\"}}")
                            .getAsJsonObject(), 0, 6);
            var denied = new WorkspaceAutomation.Change(target, List.of(), List.of(), null, null, deniedEdit);
            for (var operation : List.of(WorkspaceAutomation.Operation.PREVIEW, WorkspaceAutomation.Operation.APPLY)) {
                var failure = assertThrows(ExecutionException.class, () -> call(session, operation, List.of(), List.of(denied), ""));
                assertInstanceOf(SecurityException.class, failure.getCause());
            }
            var replacement = "a".repeat(599) + "😀!";
            var edit = new WorkspaceAutomation.Change(target, List.of(), List.of(), null,
                    new WorkspaceAutomation.LiteralChange("😀", replacement, 0, 2));
            var preview = call(session, WorkspaceAutomation.Operation.PREVIEW, List.of(), List.of(edit), "")
                    .detail().getAsJsonArray().get(0).getAsJsonObject();
            assertEquals("😀", preview.get("before").getAsString());
            assertEquals("a".repeat(599) + "… (602 UTF-16)", preview.get("after").getAsString());
            assertEquals(0, preview.get("start").getAsInt());
            assertEquals("😀 end", FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText()));
            var none = new WorkspaceAutomation.Change(target, List.of(), List.of(), null,
                    new WorkspaceAutomation.LiteralChange("missing", "new", 0, 6));
            assertEquals("", call(session, WorkspaceAutomation.Operation.APPLY, List.of(), List.of(none), "").transactionId());
            var outside = new WorkspaceAutomation.Change(target, List.of(), List.of(), null,
                    new WorkspaceAutomation.LiteralChange("end", "new", 0, 7));
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.APPLY,
                    List.of(), List.of(outside), ""));
            FxTestUtil.runAndWait(() -> window.setReadOnly(true));
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.APPLY,
                    List.of(), List.of(edit), ""));
            assertEquals("😀 end", FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText()));
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); host.dispose(); host.hide(); });
        }
    }

    @Test void scopedNativeChangesCanBePreviewedInspectedAndUndoneOnlyAtTheExpectedRevision() throws Exception {
        var window = FxTestUtil.callAndWait(EditorWindow::new);
        var session = FxTestUtil.callAndWait(() -> {
            window.show();
            window.getEditor().replaceDocument(new Document("😀 title"));
            var value = new EditorPluginSession(window.getEditor(), Set.of(WorkspaceAutomation.READ, WorkspaceAutomation.EDIT,
                    "document.edit", "document.read", "document.metadata", "document.format", "host.commands.automation"));
            value.setWorkspace(window, Map.of());
            return value;
        });
        try {
            GuiTestSupport.pulses();
            var target = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "")
                    .documents().getFirst().reference();
            var payload = com.google.gson.JsonParser.parseString("""
                    {"operations":[
                      {"kind":"METADATA","scopeStart":0,"scopeEnd":8,"payload":{"properties":{"TITLE":"My title"}}},
                      {"kind":"FORMAT","scopeStart":3,"scopeEnd":8,"payload":{"spans":[{"start":3,"end":8,"bold":true}]}}
                    ]}
                    """).getAsJsonObject();
            var outside = new WorkspaceAutomation.Change(target, List.of(), List.of(), null, null,
                    new WorkspaceNative.Edit(WorkspaceNative.Kind.COMPOUND, payload, 3, 8));
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.APPLY,
                    List.of(), List.of(outside), ""));
            var change = new WorkspaceAutomation.Change(target, List.of(), List.of(), null, null,
                    new WorkspaceNative.Edit(WorkspaceNative.Kind.COMPOUND, payload, 0, 8));
            var preview = call(session, WorkspaceAutomation.Operation.PREVIEW, List.of(), List.of(change), "")
                    .detail().getAsJsonArray().get(0).getAsJsonObject();
            assertTrue(preview.get("formatChanged").getAsBoolean());
            assertTrue(preview.get("attributesChanged").getAsBoolean());
            assertTrue(query(session, WorkspaceAutomation.Operation.INSPECT, target, 0, 8, "METADATA")
                    .detail().getAsJsonObject().isEmpty());
            var transaction = call(session, WorkspaceAutomation.Operation.APPLY, List.of(), List.of(change), "");
            var edited = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "")
                    .documents().getFirst().reference();
            assertTrue(edited.revision() > target.revision());
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.VERIFY,
                    List.of(target), List.of(), ""));
            assertEquals("My title", query(session, WorkspaceAutomation.Operation.INSPECT, edited, 0, 8, "METADATA")
                    .detail().getAsJsonObject().get("TITLE").getAsString());
            assertEquals("BOLD", query(session, WorkspaceAutomation.Operation.INSPECT, edited, 3, 8, "FORMATTING")
                    .detail().getAsJsonObject().getAsJsonArray("runs").get(0).getAsJsonObject().get("weight").getAsString());
            call(session, WorkspaceAutomation.Operation.UNDO, List.of(), List.of(), transaction.transactionId());
            assertThrows(ExecutionException.class, () -> call(session, WorkspaceAutomation.Operation.UNDO,
                    List.of(), List.of(), transaction.transactionId()));
            var restored = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "")
                    .documents().getFirst().reference();
            assertTrue(query(session, WorkspaceAutomation.Operation.INSPECT, restored, 0, 8, "METADATA")
                    .detail().getAsJsonObject().isEmpty());
            assertEquals("😀 title", FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText()));
            var command = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                    restored, 3, 8, List.of(restored), List.of(), "", "view.zoom", "125");
            session.automateWorkspace(command).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.awaitCondition(() -> window.getZoomController().getZoom() == 125, "Deferred command");
            var selected = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "").documents().getFirst();
            assertEquals(3, selected.selectionStart());
            assertEquals(8, selected.selectionEnd());
            var invalid = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                    selected.reference(), 1, 8, List.of(), List.of(), "", "view.zoom", "150");
            assertThrows(ExecutionException.class, () -> session.automateWorkspace(invalid).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertEquals(125, FxTestUtil.callAndWait(() -> window.getZoomController().getZoom()));
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); window.disposeFeatures(); window.hide(); });
        }
    }

    @Test void queuedCommandsRevalidateTheSourceBeforeDispatchAndRespectReadOnlyState() throws Exception {
        var host = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var origin = FxTestUtil.callAndWait(() -> {
            host.show();
            return host.newDocument();
        });
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(origin.getEditor(), Set.of(WorkspaceAutomation.READ,
                    "host.commands.automation", "document.read"));
            value.setWorkspace(origin, Map.of());
            return value;
        });
        try {
            var other = FxTestUtil.callAndWait(host::newDocument);
            GuiTestSupport.pulses();
            var list = call(session, WorkspaceAutomation.Operation.LIST, List.of(), List.of(), "");
            var target = list.documents().stream().filter(WorkspaceAutomation.OpenDocument::active)
                    .findFirst().orElseThrow().reference();
            var source = list.documents().stream().filter(doc -> !doc.active()).findFirst().orElseThrow().reference();
            var reveal = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                    target, 0, 0, List.of(source), List.of(), "", "structure.filter", "title");
            FxTestUtil.runAndWait(() -> {
                session.automateWorkspace(reveal).toCompletableFuture().join();
                other.getEditor().replaceDocument(new Document("Modified before dispatch"));
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                assertSame(other, host.activeDocument());
                assertEquals("", origin.getStructureView().getSearchField().getText());
                origin.setReadOnly(true);
            });
            var catalog = query(session, WorkspaceAutomation.Operation.COMMANDS, target, 0, 0, "");
            assertFalse(catalog.commands().stream().filter(command -> command.id().equals("library.insertSnippet"))
                    .findFirst().orElseThrow().enabled());
            assertThrows(ExecutionException.class, () -> session.automateWorkspace(reveal)
                    .toCompletableFuture().get(5, TimeUnit.SECONDS));
            var depth = new WorkspaceAutomation.Request(session.documentId(), WorkspaceAutomation.Operation.COMMAND,
                    target, 0, 0, List.of(), List.of(), "", "structure.depth", "2");
            session.automateWorkspace(depth).toCompletableFuture().get(5, TimeUnit.SECONDS);
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                assertSame(origin, host.activeDocument());
                assertEquals(2, origin.getStructureView().getMaximumLevel().getValue());
                assertFalse(WorkspaceCommands.available(origin, "example", "navigation.back"));
                assertFalse(WorkspaceCommands.available(origin, "example", "navigation.forward"));
            });
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); host.dispose(); host.hide(); });
        }
    }

    @Test void parameterValidationRestrictsViewCommandsAndLibraryArguments() {
        for (String id : List.of("view.zoomIn", "navigation.back", "structure.filter", "menu.language.de-DE",
                "menu.lineWrap.WORD", "menu.recentFiles.12", "plugin.other/ui/command")) {
            assertTrue(WorkspaceCommands.allowed(id, "example"), id);
        }
        for (String id : List.of("plugin.example/ui/command", "menu.recentFiles.0", "menu.recentFiles.100",
                "plugins.manage", "menu.language.de/DE")) {
            assertFalse(WorkspaceCommands.allowed(id, "example"), id);
        }
        for (String value : List.of("25", "400")) WorkspaceCommands.validateArgument("view.zoom", value);
        for (String value : List.of("1", "6")) WorkspaceCommands.validateArgument("structure.depth", value);
        for (String value : List.of("DATE", "ISO_DATE", "TIME", "TIME_SECONDS")) {
            WorkspaceCommands.validateArgument("insert.dateTime", value);
        }
        for (var invalid : Map.of("view.zoom", "401", "structure.depth", "0", "insert.dateTime", "HOUR",
                "insert.specialCharacter", "U+110000", "insert.insertShortcut", "two words",
                "library.insertSnippet", "bad\nname", "library.newFromTemplate", "",
                "view.zoomIn", "125").entrySet()) {
            assertThrows(IllegalArgumentException.class,
                    () -> WorkspaceCommands.validateArgument(invalid.getKey(), invalid.getValue()), invalid.getKey());
        }
    }

    private static WorkspaceAutomation.Result query(EditorPluginSession session, WorkspaceAutomation.Operation operation,
            WorkspaceAutomation.Reference target, int start, int end, String query) throws Exception {
        return session.automateWorkspace(new WorkspaceAutomation.Request(session.documentId(), operation, target,
                start, end, List.of(), List.of(), "", query)).toCompletableFuture().get(5, TimeUnit.SECONDS);
    }

    @Test void parameterizedInsertionsUseTheLocalWritingLibrary() throws Exception {
        var workspace = FxTestUtil.callAndWait(WorkspaceWindow::new);
        FxTestUtil.runAndWait(workspace::show);
        GuiTestSupport.pulses();
        var window = FxTestUtil.callAndWait(() -> workspace.activeDocument() == null ? workspace.newDocument() : workspace.activeDocument());
        var snippets = de.richmarkdown.io.MarkdownLibraryStore.userLibrary(de.richmarkdown.io.MarkdownLibraryStore.Kind.SNIPPET);
        var templates = de.richmarkdown.io.MarkdownLibraryStore.userLibrary(de.richmarkdown.io.MarkdownLibraryStore.Kind.TEMPLATE);
        String suffix = java.util.UUID.randomUUID().toString().substring(0, 8);
        var snippet = snippets.save(null, "Automation snippet " + suffix, ";test" + suffix, "Local snippet");
        var template = templates.save(null, "Automation template " + suffix, "", "# Local template");
        try {
            FxTestUtil.runAndWait(() -> window.getEditor().replaceDocument(new Document("")));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> WorkspaceCommands.execute(window, "insert.specialCharacter", 0, "U+00A9", () -> { }));
            GuiTestSupport.pulses();
            assertTrue(FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText()).contains("©"));
            FxTestUtil.runAndWait(() -> WorkspaceCommands.execute(window, "insert.dateTime", 0, "ISO_DATE", () -> { }));
            GuiTestSupport.pulses();
            assertTrue(FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText())
                    .contains(java.time.LocalDate.now().toString()));
            FxTestUtil.runAndWait(() -> WorkspaceCommands.execute(window, "insert.insertShortcut", 0, snippet.shortcut(), () -> { }));
            awaitText(window, "Local snippet");
            FxTestUtil.runAndWait(() -> window.getEditor().replaceDocument(new Document("")));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> WorkspaceCommands.execute(window, "library.insertSnippet", 0, snippet.name(), () -> { }));
            awaitText(window, "Local snippet");
            FxTestUtil.runAndWait(() -> WorkspaceCommands.execute(window, "library.newFromTemplate", 0, template.name(), () -> { }));
            for (int attempt = 0; attempt < 50; attempt++) {
                GuiTestSupport.pulses();
                if (FxTestUtil.callAndWait(() -> workspace.activeDocument().getEditor().getMarkdownSource().contains("# Local template"))) return;
                Thread.sleep(100);
            }
            fail("Local template did not create a document");
        } finally {
            snippets.delete(snippet.id());
            templates.delete(template.id());
            FxTestUtil.runAndWait(() -> { workspace.dispose(); workspace.hide(); });
        }
    }

    private static void awaitText(de.richmarkdown.ui.EditorWindow window, String text) throws Exception {
        for (int attempt = 0; attempt < 50; attempt++) {
            GuiTestSupport.pulses();
            if (FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText().contains(text))) return;
            Thread.sleep(100);
        }
        fail("Expected inserted text: " + text);
    }

    private static WorkspaceAutomation.Result call(EditorPluginSession session, WorkspaceAutomation.Operation operation,
            List<WorkspaceAutomation.Reference> sources, List<WorkspaceAutomation.Change> changes, String id) throws Exception {
        return session.automateWorkspace(new WorkspaceAutomation.Request(session.documentId(), operation, null,
                0, 0, sources, changes, id)).toCompletableFuture().get(5, TimeUnit.SECONDS);
    }
}
