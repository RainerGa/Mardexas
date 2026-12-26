/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.plugins.TextEdit;
import de.richmarkdown.plugins.WorkspaceAutomation;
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
                    "document.edit", "document.read", "document.paragraphs", "host.commands.automation"), _ -> { });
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
