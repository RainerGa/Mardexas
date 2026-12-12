/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginStructureTest {
    private Stage stage;
    private MarkdownEditor editor;
    private EditorPluginSession session;
    private static final DocumentTable TABLE = new DocumentTable(List.of(
            List.of(new DocumentTable.Cell("a😀", DocumentTable.Alignment.CENTER), new DocumentTable.Cell("b", DocumentTable.Alignment.RIGHT)),
            List.of(new DocumentTable.Cell("c", DocumentTable.Alignment.LEFT), new DocumentTable.Cell("d", DocumentTable.Alignment.LEFT))));
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); stage = new Stage();
            stage.setScene(new Scene(editor.getControl(), 800, 600)); stage.show();
            editor.replaceDocument(new Document("before\nafter\n"));
            session = new EditorPluginSession(editor, Set.of("document.read", "document.structure", "document.tables", "document.format", "document.links"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    private DocumentSnapshot read() { return session.readDocument(session.documentId()).toCompletableFuture().join(); }
    private DocumentTable.Snapshot table(int position) {
        var snapshot = read();
        return session.readTable(new DocumentPosition(snapshot.documentId(), snapshot.revision(), position)).toCompletableFuture().join();
    }
    private long apply(DocumentTableEdit.Operation operation, int position, DocumentTable value) {
        var snapshot = read();
        return session.applyTableEdit(new DocumentTableEdit(snapshot.documentId(), snapshot.revision(), position, operation, value)).toCompletableFuture().join();
    }
    private void undo() { FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent())); FxTestUtil.flushFxEvents(); }
    @Test void insertsReadsReplacesAndRemovesTablesWithOneUndoEachAndPreservesAdjacentText() {
        var before = read();
        int history = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        assertTrue(apply(DocumentTableEdit.Operation.INSERT, 7, TABLE) > before.revision());
        assertEquals(TABLE, table(7).table());
        assertTrue(read().text().startsWith("before\na😀\u200bb\u200bc\u200bd\nafter"));
        assertEquals(history + 1, FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getUndoStackSize()));
        assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("a😀"));
        undo(); assertEquals(before.text(), read().text());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent())); FxTestUtil.flushFxEvents();
        assertEquals(TABLE, table(7).table());
        var replacement = new DocumentTable(List.of(List.of(new DocumentTable.Cell("changed", DocumentTable.Alignment.RIGHT))));
        apply(DocumentTableEdit.Operation.REPLACE, 8, replacement); assertEquals(replacement, table(7).table());
        undo(); assertEquals(TABLE, table(7).table());
        apply(DocumentTableEdit.Operation.REMOVE, 7, null);
        assertNull(table(7).table()); assertEquals("before\n\nafter\n", read().text());
        undo(); assertEquals(TABLE, table(7).table());
    }
    @Test void queriesPaginateReadOnlyDocumentsAndRejectStaleForeignAndRevokedRequests() {
        apply(DocumentTableEdit.Operation.INSERT, 7, TABLE);
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        var snapshot = read();
        var first = session.readStructure(new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), 0, 2)).toCompletableFuture().join();
        assertTrue(first.readOnly()); assertTrue(first.hasMore()); assertEquals(2, first.paragraphs().getLast().tableRows());
        assertEquals(TABLE, table(7).table()); assertTrue(table(7).readOnly());
        var last = session.readStructure(new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), first.nextStart(), 256)).toCompletableFuture().join();
        assertFalse(last.hasMore()); assertEquals(snapshot.text().length(), last.nextStart());
        assertThrows(Exception.class, () -> apply(DocumentTableEdit.Operation.REMOVE, 7, null));
        assertThrows(Exception.class, () -> session.readTable(new DocumentPosition("foreign", snapshot.revision(), 7)).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.readStructure(new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), 1, 1)).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> { editor.getControl().setEditable(true); editor.replaceDocument(new Document("different")); });
        assertThrows(Exception.class, () -> session.readTable(new DocumentPosition(snapshot.documentId(), snapshot.revision(), 7)).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.applyTableEdit(new DocumentTableEdit(snapshot.documentId(), snapshot.revision(), 7,
                DocumentTableEdit.Operation.REMOVE, null)).toCompletableFuture().join());
        session.revoke(); assertThrows(Exception.class, () -> session.readStructure(new DocumentStructure.Query(session.documentId(), 1, 0, 1)).toCompletableFuture().join());
    }
    @Test void tableAndStructureCapabilitiesDoNotFollowFromTextOrParagraphGrants() {
        var denied = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.paragraphs", "document.format")));
        try {
            var snapshot = denied.readDocument(denied.documentId()).toCompletableFuture().join();
            assertThrows(Exception.class, () -> denied.applyTableEdit(new DocumentTableEdit(snapshot.documentId(), snapshot.revision(), 0,
                    DocumentTableEdit.Operation.INSERT, TABLE)).toCompletableFuture().join());
            assertThrows(Exception.class, () -> denied.readTable(new DocumentPosition(snapshot.documentId(), snapshot.revision(), 0)).toCompletableFuture().join());
            assertThrows(Exception.class, () -> denied.readStructure(new DocumentStructure.Query(snapshot.documentId(), snapshot.revision(), 0, 1)).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(denied::close); }
    }
    @Test void richTablesRequireSecondaryHostConsentAndPreserveNativeUndoAndMarkdownLinks() {
        var style = new DocumentFormatting.Span(0, 4, true, true, null, null);
        var cell = new DocumentTable.Cell("test", DocumentTable.Alignment.RIGHT, List.of(style),
                List.of(new DocumentLinks.Span(0, 4, "https://example.org")));
        var rich = new DocumentTable(List.of(List.of(cell)));
        var limited = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.tables")));
        try {
            var snapshot = limited.readDocument(limited.documentId()).toCompletableFuture().join();
            for (var value : List.of(cell, new DocumentTable.Cell("test", DocumentTable.Alignment.RIGHT, List.of(style), List.of()),
                    new DocumentTable.Cell("test", DocumentTable.Alignment.RIGHT, List.of(), cell.links()))) {
                assertThrows(Exception.class, () -> limited.applyTableEdit(new DocumentTableEdit(snapshot.documentId(), snapshot.revision(), 7,
                        DocumentTableEdit.Operation.INSERT, new DocumentTable(List.of(List.of(value))))).toCompletableFuture().join());
                assertEquals(snapshot.text(), read().text());
            }
        } finally { FxTestUtil.runAndWait(limited::close); }
        var before = read();
        apply(DocumentTableEdit.Operation.INSERT, 7, rich);
        var current = read();
        var query = new DocumentPosition(current.documentId(), current.revision(), 7);
        var result = session.readRichTable(query).toCompletableFuture().join();
        var actual = result.table().rows().getFirst().getFirst();
        assertEquals(cell.text(), actual.text()); assertEquals(cell.links(), actual.links());
        assertTrue(actual.formatting().stream().allMatch(span -> span.italic() && span.style().weight() == DocumentFormatting.Weight.BOLD));
        String markdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        assertTrue(markdown.contains("https://example.org")); assertTrue(markdown.contains("test"));
        undo(); assertEquals(before.text(), read().text());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()));
        FxTestUtil.flushFxEvents();
        var redone = read();
        assertEquals(result.table(), session.readRichTable(new DocumentPosition(redone.documentId(), redone.revision(), 7)).toCompletableFuture().join().table());
        assertThrows(Exception.class, () -> session.readRichTable(query).toCompletableFuture().join());
    }
    @Test void objectMetadataWorksReadOnlyAndRejectsMissingConsentForeignStaleAndRevokedScopes() {
        FxTestUtil.runAndWait(() -> { editor.replaceDocument(new Document("a\ufeff@Name\ufeffb")); editor.getControl().setEditable(false); });
        var snapshot = read();
        var query = new DocumentObjects.Query(snapshot.documentId(), snapshot.revision(), 0, 64);
        var page = session.readObjects(query).toCompletableFuture().join();
        assertTrue(page.readOnly()); assertEquals("@Name", page.entries().getFirst().value());
        assertEquals(1, page.entries().getFirst().start()); assertEquals(8, page.entries().getFirst().end());
        assertThrows(Exception.class, () -> session.readObjects(new DocumentObjects.Query("foreign", snapshot.revision(), 0, 64)).toCompletableFuture().join());
        var denied = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.images", "document.blocks")));
        try {
            var current = denied.readDocument(denied.documentId()).toCompletableFuture().join();
            assertThrows(Exception.class, () -> denied.readObjects(new DocumentObjects.Query(current.documentId(), current.revision(), 0, 64)).toCompletableFuture().join());
            assertThrows(Exception.class, () -> denied.readRichTable(new DocumentPosition(current.documentId(), current.revision(), 0)).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(denied::close); }
        FxTestUtil.runAndWait(() -> { editor.getControl().setEditable(true); editor.replaceDocument(new Document("changed")); });
        assertThrows(Exception.class, () -> session.readObjects(query).toCompletableFuture().join());
        session.revoke(); assertThrows(Exception.class, () -> session.readObjects(query).toCompletableFuture().join());
    }
    @Test void emptyTableSurvivesExportAndUndoRedoThenCanBeRemoved() {
        var empty = new DocumentTable(List.of(List.of(new DocumentTable.Cell("", DocumentTable.Alignment.CENTER))));
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("")));
        apply(DocumentTableEdit.Operation.INSERT, 0, empty);
        assertEquals(empty, table(0).table());
        undo(); assertNull(table(0).table());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent())); FxTestUtil.flushFxEvents();
        assertEquals(empty, table(0).table());
        apply(DocumentTableEdit.Operation.REMOVE, 0, null); assertNull(table(0).table());
        undo(); assertEquals(empty, table(0).table());
    }
}
