/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import javafx.scene.Scene;
import javafx.stage.Stage;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginCommandTest {
    private Stage stage;
    private MarkdownEditor editor;
    private EditorPluginSession session;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); stage = new Stage();
            stage.setScene(new Scene(editor.getControl(), 800, 600)); stage.show();
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            editor.setMarkdown("Hello **world** 😀");
            session = new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.history", "document.selection"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    private DocumentSnapshot read() { return session.readDocument(session.documentId()).toCompletableFuture().join(); }
    private com.gluonhq.richtextarea.viewmodel.RichTextAreaViewModel model() {
        return ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
    }
    private DocumentCommand command(DocumentCommand.Kind kind, int start, int end) {
        var snapshot = read(); return new DocumentCommand(snapshot.documentId(), snapshot.revision(), kind, start, end);
    }
    private DocumentCommand.Result execute(DocumentCommand.Kind kind, int start, int end) {
        return session.executeDocumentCommand(command(kind, start, end)).toCompletableFuture().join();
    }

    @Test void caretReadIsScopedAndUsesExportedUtf16Coordinates() throws Exception {
        var scoped = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.caret.read")));
        try {
            FxTestUtil.runAndWait(() -> {
                editor.setMarkdown("😀 [ ] Task");
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> model().setCaretPosition(1));
            var caret = scoped.readDocumentCaret(scoped.documentId()).toCompletableFuture().join();
            assertEquals(2, caret.position());
            assertThrows(java.util.concurrent.CompletionException.class,
                    () -> scoped.readDocumentCaret("foreign").toCompletableFuture().join());
            assertThrows(java.util.concurrent.CompletionException.class,
                    () -> session.readDocumentCaret(session.documentId()).toCompletableFuture().join());
        } finally {
            FxTestUtil.runAndWait(scoped::close);
        }
        assertThrows(java.util.concurrent.CompletionException.class,
                () -> scoped.readDocumentCaret(scoped.documentId()).toCompletableFuture().join());
    }

    @Test void historyCompletesAfterActualUndoAndRedoAndRetainsStyles() {
        var before = read();
        session.applyEdit(new DocumentEdit(before.documentId(), before.revision(), List.of(new TextEdit(0, 5, "Hi"))))
                .toCompletableFuture().join();
        var changed = read(); assertTrue(changed.text().startsWith("Hi world"));
        var undone = execute(DocumentCommand.Kind.UNDO, 0, 0);
        assertTrue(undone.performed()); assertTrue(undone.revision() > changed.revision());
        assertEquals(before.text(), read().text());
        assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("**world**"));
        var redone = execute(DocumentCommand.Kind.REDO, 0, 0);
        assertTrue(redone.performed()); assertTrue(redone.revision() > undone.revision());
        assertEquals(changed.text(), read().text());
        assertThrows(IllegalStateException.class, () -> FxTestUtil.callAndWait(this::model).undoImmediately());
    }

    @Test void emptyHistoryReturnsUnavailableAndSelectionDoesNotCreateUndoOrDirtyState() {
        FxTestUtil.runAndWait(() -> model().openImmediately(new Document("clean")));
        var before = read();
        assertFalse(execute(DocumentCommand.Kind.UNDO, 0, 0).performed());
        assertFalse(execute(DocumentCommand.Kind.REDO, 0, 0).performed());
        assertTrue(execute(DocumentCommand.Kind.SELECT_ALL, 0, 0).performed());
        assertEquals(before.revision(), read().revision());
        FxTestUtil.runAndWait(() -> {
            assertEquals(0, model().getUndoStackSize()); assertEquals(0, model().getRedoStackSize());
            assertTrue(model().isSaved()); assertTrue(editor.getControl().getSelection().isDefined());
        });
        execute(DocumentCommand.Kind.CLEAR_SELECTION, 0, 0);
        FxTestUtil.runAndWait(() -> assertFalse(editor.getControl().getSelection().isDefined()));
    }

    @Test void readOnlyPermitsSelectionAndRevealButRejectsHistoryAndKeepsCurrentCaretOnReveal() {
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        execute(DocumentCommand.Kind.SELECT_RANGE, 0, 5);
        int caret = FxTestUtil.callAndWait(() -> editor.getControl().getCaretPosition());
        execute(DocumentCommand.Kind.REVEAL_POSITION, 6, 6);
        assertEquals(caret, FxTestUtil.callAndWait(() -> editor.getControl().getCaretPosition()));
        FxTestUtil.runAndWait(() -> assertEquals(5, editor.getControl().getSelection().getLength()));
        var undo = command(DocumentCommand.Kind.UNDO, 0, 0);
        assertThrows(Exception.class, () -> session.executeDocumentCommand(undo).toCompletableFuture().join());
    }

    @Test void selectionMapsExportedEmojiCoordinatesAndRejectsPartialAtomicUnits() {
        String family = "👨‍👩‍👧‍👦";
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("a" + family + "z")));
        execute(DocumentCommand.Kind.SELECT_RANGE, 1, 1 + family.length());
        FxTestUtil.runAndWait(() -> {
            var selected = editor.getControl().getSelection();
            assertEquals(1, selected.getLength());
            assertEquals(family, model().getTextBuffer().getText(selected.getStart(), selected.getEnd()));
        });
        var partial = command(DocumentCommand.Kind.SELECT_RANGE, 3, 1 + family.length());
        assertThrows(Exception.class, () -> session.executeDocumentCommand(partial).toCompletableFuture().join());
        execute(DocumentCommand.Kind.SELECT_RANGE, 1 + family.length(), 1 + family.length());
        FxTestUtil.runAndWait(() -> {
            assertFalse(editor.getControl().getSelection().isDefined());
            assertEquals(2, model().getCaretPosition());
            assertEquals(1 + family.length(), editor.getControl().getCaretPosition());
        });
    }

    @Test void editingPermissionDoesNotGrantHistoryOrSelectionAndForeignScopesAreRejected() {
        var denied = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.edit")));
        try {
            var snapshot = denied.readDocument(denied.documentId()).toCompletableFuture().join();
            for (var kind : List.of(DocumentCommand.Kind.UNDO, DocumentCommand.Kind.SELECT_ALL)) {
                assertThrows(Exception.class, () -> denied.executeDocumentCommand(new DocumentCommand(snapshot.documentId(), snapshot.revision(),
                        kind, 0, 0)).toCompletableFuture().join());
            }
            var other = new DocumentCommand("foreign", read().revision(), DocumentCommand.Kind.SELECT_ALL, 0, 0);
            assertThrows(Exception.class, () -> session.executeDocumentCommand(other).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(denied::close); }
    }

    @Test void rejectsStaleAndRevokesQueuedHistoryBeforeExecution() {
        var select = command(DocumentCommand.Kind.SELECT_ALL, 0, 0);
        var pending = new AtomicReference<CompletionStage<DocumentCommand.Result>>();
        FxTestUtil.runAndWait(() -> {
            submitWhileFxBlocked(select, pending);
            editor.replaceDocument(new Document("Changed by user"));
        });
        assertThrows(Exception.class, () -> pending.get().toCompletableFuture().join());
        var undo = command(DocumentCommand.Kind.UNDO, 0, 0);
        FxTestUtil.runAndWait(() -> {
            submitWhileFxBlocked(undo, pending);
            session.revoke();
        });
        assertThrows(Exception.class, () -> pending.get().toCompletableFuture().join());
        assertEquals("Changed by user", FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
    }

    private void submitWhileFxBlocked(DocumentCommand command, AtomicReference<CompletionStage<DocumentCommand.Result>> pending) {
        Thread caller = new Thread(() -> pending.set(session.executeDocumentCommand(command)));
        caller.start();
        try { caller.join(); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
    }
}
