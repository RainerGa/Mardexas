/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginIntegrationTest {
    private Stage stage;
    private MarkdownEditor editor;
    private EditorPluginSession session;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            stage = new Stage(); stage.setScene(new Scene(editor.getControl(), 800, 600)); stage.show();
            editor.setMarkdown("Hello **world**");
            session = new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.format", "document.paragraphs"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    private DocumentSnapshot read() { return session.readDocument(session.documentId()).toCompletableFuture().join(); }
    private RichTextAreaSkin skin() { return (RichTextAreaSkin) editor.getControl().getSkin(); }
    private static void typed(MarkdownEditor editor, String text) {
        javafx.event.Event.fireEvent(editor.getControl(), new KeyEvent(KeyEvent.KEY_TYPED, text, "", KeyCode.UNDEFINED,
                false, false, false, false));
    }

    @Test void appliesAtomicRevisionBoundBatchWithOneUndoAndPreservesStyles() {
        DocumentSnapshot before = read();
        var edit = new DocumentEdit(before.documentId(), before.revision(), List.of(new TextEdit(0, 5, "Hi"), new TextEdit(6, 11, "plugins")));
        long next = session.applyEdit(edit).toCompletableFuture().join();
        assertTrue(next > before.revision());
        assertEquals("Hi plugins", read().text());
        FxTestUtil.runAndWait(() -> {
            assertEquals(1, skin().getViewModel().getUndoStackSize());
            editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent());
        });
        assertEquals(before.text(), read().text());
        assertThrows(Exception.class, () -> session.applyEdit(edit).toCompletableFuture().join());
        assertTrue(FxTestUtil.callAndWait(() -> editor.getMarkdownSource().contains("**world**")));
    }

    @Test void taskMarkerEditPreservesSelectionStylesAndSingleStepUndoWithAnEmojiPrefix() {
        FxTestUtil.runAndWait(() -> {
            editor.setMarkdown("😀 **[ ]** *Task*");
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        var before = read();
        int marker = before.text().indexOf("[ ]") + 1;
        assertTrue(marker > 1);
        var original = FxTestUtil.callAndWait(editor::getMarkdownSource);
        var selection = FxTestUtil.callAndWait(() -> {
            var model = skin().getViewModel();
            var buffer = model.getTextBuffer();
            var selected = new Selection(buffer.getInternalPosition(before.text().indexOf("Task")), buffer.getTextLength());
            model.setCaretPosition(selected.getEnd());
            model.setSelection(selected);
            return selected;
        });
        int history = FxTestUtil.callAndWait(() -> skin().getViewModel().getUndoStackSize());
        var change = new DocumentEdit(before.documentId(), before.revision(), List.of(new TextEdit(marker, marker + 1, "X")));
        assertTrue(session.applyEdit(change).toCompletableFuture().join() > before.revision());
        assertEquals(before.text().replace("[ ]", "[X]"), read().text());
        FxTestUtil.runAndWait(() -> {
            assertEquals(original.replace("[ ", "[X"), editor.getMarkdownSource());
            assertEquals(selection, skin().getViewModel().getSelection());
            assertEquals(history + 1, skin().getViewModel().getUndoStackSize());
            assertTrue(skin().getViewModel().undoImmediately());
            assertEquals(original, editor.getMarkdownSource());
        });
        assertThrows(Exception.class, () -> session.applyEdit(change).toCompletableFuture().join());
        var current = read();
        var ordinary = new DocumentEdit(current.documentId(), current.revision(), List.of(new TextEdit(0, 1, "x")));
        assertThrows(Exception.class, () -> session.applyEdit(ordinary).toCompletableFuture().join());
        assertEquals(before.text(), read().text());
        int letter = current.text().indexOf("Task");
        session.applyEdit(new DocumentEdit(current.documentId(), current.revision(),
                List.of(new TextEdit(letter, letter + 1, "x")))).toCompletableFuture().join();
        assertEquals(before.text().replace("Task", "xask"), read().text());
    }

    @Test void paragraphBatchCreatesHeadingsAndListsWithOneUndoAndRejectsStaleRevision() {
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("one\ntwo\nthree")));
        var before = read();
        int history = FxTestUtil.callAndWait(() -> skin().getViewModel().getUndoStackSize());
        var formatting = new DocumentParagraphFormatting(before.documentId(), before.revision(), List.of(
                new DocumentParagraphFormatting.Span(0, 4, new DocumentParagraphFormatting.Style(2, null, null, null, null, null, null, null, null)),
                new DocumentParagraphFormatting.Span(4, 8, new DocumentParagraphFormatting.Style(null, null,
                        DocumentParagraphFormatting.ListStyle.NUMBERED, 1, 7, null, null, null, null))));
        assertTrue(session.applyParagraphFormatting(formatting).toCompletableFuture().join() > before.revision());
        assertEquals(before.text(), read().text());
        FxTestUtil.runAndWait(() -> {
            assertEquals(history + 1, skin().getViewModel().getUndoStackSize());
            var snapshot = editor.getDocumentSnapshot();
            var heading = (com.gluonhq.richtextarea.model.TextDecoration) snapshot.getDecorations().getFirst().getDecoration();
            assertEquals(24.0, heading.getFontSize());
            assertTrue(editor.getMarkdownSource().contains("## one"));
            assertTrue(snapshot.getDecorations().stream().anyMatch(run -> run.getParagraphDecoration().getStartNumber() == 7
                    && run.getParagraphDecoration().getGraphicType() == com.gluonhq.richtextarea.model.ParagraphDecoration.GraphicType.NUMBERED_LIST));
        });
        assertThrows(Exception.class, () -> session.applyParagraphFormatting(formatting).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        assertEquals(before.text(), read().text());
        assertFalse(FxTestUtil.callAndWait(() -> editor.getMarkdownSource().contains("## one")));
    }

    @Test void paragraphChangesRequireHostGrantWritableStateAndCompleteParagraphs() {
        var before = read();
        var style = new DocumentParagraphFormatting.Style(1, null, null, null, null, null, null, null, null);
        var valid = new DocumentParagraphFormatting(before.documentId(), before.revision(), List.of(
                new DocumentParagraphFormatting.Span(0, before.text().length(), style)));
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        assertThrows(Exception.class, () -> session.applyParagraphFormatting(valid).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(true));
        assertThrows(Exception.class, () -> session.applyParagraphFormatting(new DocumentParagraphFormatting(before.documentId(), before.revision(),
                List.of(new DocumentParagraphFormatting.Span(1, before.text().length(), style)))).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> {
            try (var denied = new EditorPluginSession(editor, Set.of("document.format"))) {
                assertThrows(Exception.class, () -> denied.applyParagraphFormatting(new DocumentParagraphFormatting(denied.documentId(), 1,
                        valid.spans())).toCompletableFuture().join());
            }
        });
        assertEquals(before.text(), read().text());
        session.revoke();
        assertThrows(Exception.class, () -> session.applyParagraphFormatting(valid).toCompletableFuture().join());
    }

    @Test void emptyParagraphStylesSurviveSnapshotsAndRedo() throws Exception {
        var style = new DocumentParagraphFormatting.Style(2, DocumentParagraphFormatting.Alignment.CENTER,
                null, null, null, null, null, null, null);
        for (String text : List.of("", "one😀\n")) {
            FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document(text)));
            var before = read();
            var request = new DocumentParagraphFormatting(before.documentId(), before.revision(), List.of(
                    new DocumentParagraphFormatting.Span(text.length(), text.length(), style)));
            session.applyParagraphFormatting(request).toCompletableFuture().join();
            var last = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getDecorations().getLast());
            FxTestUtil.runAndWait(() -> {
                assertEquals(text.length(), last.getStart()); assertEquals(0, last.getLength());
                assertEquals(24.0, ((com.gluonhq.richtextarea.model.TextDecoration) last.getDecoration()).getFontSize());
                assertEquals(javafx.scene.text.TextAlignment.CENTER, last.getParagraphDecoration().getAlignment());
            });
            FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()));
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var restored = editor.getDocumentSnapshot().getDecorations().getLast();
                assertEquals(last, restored);
                skin().getViewModel().setCaretPosition(skin().getViewModel().getTextBuffer().getTextLength());
                editor.getControl().requestFocus();
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                assertTrue(editor.getControl().isEditable(), "Editor remains writable after redo");
                typed(editor, "Z");
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var entered = editor.getDocumentSnapshot();
                assertEquals(text + "Z", entered.getText());
                assertEquals(24.0, ((com.gluonhq.richtextarea.model.TextDecoration) entered.getDecorations().getLast().getDecoration()).getFontSize());
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
            FxTestUtil.flushFxEvents();
            assertEquals(text, FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
        }
    }

    @Test void rejectsReadOnlyAndRevokesAlreadyQueuedMutation() {
        DocumentSnapshot before = read();
        var edit = new DocumentEdit(before.documentId(), before.revision(), List.of(new TextEdit(0, 5, "Denied")));
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        assertThrows(Exception.class, () -> session.applyEdit(edit).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(true));
        var queued = new AtomicReference<CompletionStage<Long>>();
        FxTestUtil.runAndWait(() -> {
            Thread submit = new Thread(() -> queued.set(session.applyEdit(edit)));
            submit.start();
            try { submit.join(); } catch (InterruptedException interrupted) { throw new AssertionError(interrupted); }
            session.revoke();
        });
        assertThrows(Exception.class, () -> queued.get().toCompletableFuture().join());
        assertEquals(before.text(), FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
    }

    @Test void rejectsEditsInsideMultiCodePointEmoji() throws Exception {
        FxTestUtil.runAndWait(() -> editor.setMarkdown("a👨‍👩‍👧‍👦b"));
        GuiTestSupport.pulses();
        DocumentSnapshot before = read();
        var edit = new DocumentEdit(before.documentId(), before.revision(), List.of(new TextEdit(3, 3, "x")));
        assertThrows(Exception.class, () -> session.applyEdit(edit).toCompletableFuture().join());
        assertEquals(before.text(), read().text());
    }

    @Test void v2ReadsLargerDocumentsWhileV1RetainsItsOriginalBudget() {
        String text = "界".repeat(400_000);
        FxTestUtil.runAndWait(() -> {
            stage.hide();
            editor.replaceDocument(new com.gluonhq.richtextarea.model.Document(text));
        });
        String id = session.documentId();
        assertThrows(Exception.class, () -> session.readDocument(id).toCompletableFuture().join());
        var snapshot = session.readDocumentV2(id).toCompletableFuture().join();
        assertEquals(id, snapshot.documentId());
        assertEquals(text, snapshot.text());
        assertThrows(Exception.class, () -> session.readDocumentV2("unregistered").toCompletableFuture().join());
    }

    @Test void readsAndEditsLargeDocumentsThroughRevisionBoundSlicesWithoutFullExport() {
        String text = "a😀b\n" + ("x".repeat(255) + "\n").repeat(4096);
        FxTestUtil.runAndWait(() -> {
            stage.hide();
            editor.replaceDocument(new com.gluonhq.richtextarea.model.Document(text));
        });
        String id = session.documentId();
        assertThrows(Exception.class, () -> session.readDocument(id).toCompletableFuture().join());
        var metadata = session.readDocumentRange(id, 0, 0).toCompletableFuture().join();
        assertEquals(text.length(), metadata.totalLength());
        assertEquals("", metadata.text());
        assertEquals("a😀b", session.readDocumentRange(id, 0, 4).toCompletableFuture().join().text());
        assertThrows(Exception.class, () -> session.readDocumentRange(id, 2, 2).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.readDocumentRange(id, 0, 65537).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.readDocumentRange("foreign", 0, 0).toCompletableFuture().join());
        var reconstructed = new StringBuilder(text.length());
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(text.length(), start + DocumentSlice.MAX_TEXT_LENGTH);
            var slice = session.readDocumentRange(id, start, end).toCompletableFuture().join();
            assertEquals(metadata.revision(), slice.revision());
            reconstructed.append(slice.text());
            start = end;
        }
        assertEquals(text, reconstructed.toString());
        int undoBefore = FxTestUtil.callAndWait(() -> skin().getViewModel().getUndoStackSize());
        var append = new DocumentEdit(id, metadata.revision(), List.of(new TextEdit(text.length(), text.length(), "!")));
        long changed = session.applyEdit(append).toCompletableFuture().join();
        assertTrue(changed > metadata.revision());
        assertEquals("!", session.readDocumentRange(id, text.length(), text.length() + 1).toCompletableFuture().join().text());
        assertThrows(Exception.class, () -> session.applyEdit(append).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> {
            assertEquals(undoBefore + 1, skin().getViewModel().getUndoStackSize());
            editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent());
        });
        assertEquals(text.length(), session.readDocumentRange(id, 0, 0).toCompletableFuture().join().totalLength());
        session.revoke();
        assertThrows(Exception.class, () -> session.readDocumentRange(id, 0, 0).toCompletableFuture().join());
    }

    @Test void extendedFormattingUsesTheSameCapabilityRevisionAndUndoTransaction() {
        var before = read();
        var style = new DocumentFormatting.Style("Noto Sans", 22.0, DocumentFormatting.Weight.SEMI_BOLD,
                "#123456", "#ffffff80", "java");
        var formatting = new DocumentFormatting(before.documentId(), before.revision(),
                List.of(new DocumentFormatting.Span(0, 5, null, null, null, null, style)));
        long next = session.applyFormatting(formatting).toCompletableFuture().join();
        assertTrue(next > before.revision());
        FxTestUtil.runAndWait(() -> {
            var actual = (com.gluonhq.richtextarea.model.TextDecoration) editor.getDocumentSnapshot().getDecorations().getFirst().getDecoration();
            assertEquals("Noto Sans", actual.getFontFamily());
            assertEquals(22.0, actual.getFontSize());
            assertEquals(javafx.scene.text.FontWeight.SEMI_BOLD, actual.getFontWeight());
            assertEquals("#123456", actual.getForeground());
            assertEquals(1, skin().getViewModel().getUndoStackSize());
            editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent());
        });
        assertEquals(before.text(), read().text());
        assertThrows(Exception.class, () -> session.applyFormatting(formatting).toCompletableFuture().join());
    }

    @Test void publishesOnlyCurrentViewsThroughExplicitHostRenderer() {
        DocumentSnapshot before = read();
        var rendered = new AtomicReference<PluginView>();
        var views = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "views"), rendered::set));
        try {
            var snapshot = views.readDocument(views.documentId()).toCompletableFuture().join();
            var view = new PluginView(snapshot.documentId(), snapshot.revision(), List.of(),
                    List.of(new PluginView.Panel("Example", "<script>plain text</script>")));
            views.publishView(view).toCompletableFuture().join();
            assertSame(view, rendered.get());
            assertThrows(Exception.class, () -> views.publishView(view).toCompletableFuture().join());
            assertThrows(Exception.class, () -> session.publishView(new PluginView(before.documentId(), before.revision(),
                    List.of(), view.panels())).toCompletableFuture().join());
            views.revoke();
            assertThrows(Exception.class, () -> views.publishView(view).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(views::close); }
    }

    @Test void formatsTextWithIndependentCapabilityAndOneUndo() throws Exception {
        DocumentSnapshot before = read();
        String originalMarkdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        var formatting = new DocumentFormatting(before.documentId(), before.revision(),
                List.of(new DocumentFormatting.Span(0, 5, true, null, true, null)));
        long revision = session.applyFormatting(formatting).toCompletableFuture().join();
        assertTrue(revision > before.revision());
        assertEquals(before.text(), read().text());
        FxTestUtil.runAndWait(() -> {
            var style = (com.gluonhq.richtextarea.model.TextDecoration) editor.getDocumentSnapshot().getDecorations().getFirst().getDecoration();
            assertEquals(javafx.scene.text.FontWeight.BOLD, style.getFontWeight());
            assertEquals(Boolean.TRUE, style.isUnderline());
        });
        FxTestUtil.runAndWait(() -> {
            assertEquals(1, skin().getViewModel().getUndoStackSize());
            editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent());
        });
        GuiTestSupport.pulses();
        assertEquals(originalMarkdown, FxTestUtil.callAndWait(editor::getMarkdownSource));
        assertThrows(Exception.class, () -> session.applyFormatting(formatting).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> {
            try (var denied = new EditorPluginSession(editor, Set.of("document.read", "document.edit"))) {
                assertThrows(Exception.class, () -> denied.applyFormatting(new DocumentFormatting(denied.documentId(), 1,
                        formatting.spans())).toCompletableFuture().join());
            }
        });
    }

    @Test void capturesLifecycleMetadataAndObservesOnlySuccessfulFileOperations(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        var notifications = new java.util.concurrent.CopyOnWriteArrayList<MarkdownEditor.Lifecycle>();
        java.util.function.Consumer<MarkdownEditor.Lifecycle> listener = notifications::add;
        var observer = FxTestUtil.callAndWait(() -> {
            editor.addLifecycleListener(listener);
            return new EditorPluginSession(editor, Set.of("document.events"));
        });
        try {
            var initial = FxTestUtil.callAndWait(() -> observer.documentEvent(DocumentEvent.Kind.OPENED));
            assertEquals(observer.documentId(), initial.documentId());
            assertThrows(Exception.class, () -> session.documentEvent(DocumentEvent.Kind.OPENED));
            var file = directory.resolve("lifecycle.md").toFile();
            FxTestUtil.callAndWait(() -> editor.saveAsync(file)).join();
            assertEquals(List.of(MarkdownEditor.Lifecycle.SAVED), notifications);
            FxTestUtil.callAndWait(() -> editor.openAsync(file)).join();
            assertEquals(List.of(MarkdownEditor.Lifecycle.SAVED, MarkdownEditor.Lifecycle.OPENED), notifications);
            assertThrows(Exception.class, () -> FxTestUtil.callAndWait(() -> editor.openAsync(directory.resolve("missing.md").toFile())).join());
            assertEquals(2, notifications.size());
            var changed = FxTestUtil.callAndWait(() -> observer.documentEvent(DocumentEvent.Kind.CHANGED));
            assertTrue(changed.revision() > initial.revision());
            observer.revoke();
            assertThrows(Exception.class, () -> FxTestUtil.callAndWait(() -> observer.documentEvent(DocumentEvent.Kind.CHANGED)));
        } finally { FxTestUtil.runAndWait(() -> { editor.removeLifecycleListener(listener); observer.close(); }); }
    }

    @Test void failingLifecycleObserverCannotTurnSuccessfulFileOperationsIntoFailures(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var notifications = new java.util.concurrent.CopyOnWriteArrayList<MarkdownEditor.Lifecycle>();
        java.util.function.Consumer<MarkdownEditor.Lifecycle> broken = event -> { throw new IllegalStateException("Observer failed"); };
        java.util.function.Consumer<MarkdownEditor.Lifecycle> healthy = notifications::add;
        FxTestUtil.runAndWait(() -> { editor.addLifecycleListener(broken); editor.addLifecycleListener(healthy); });
        try {
            var file = directory.resolve("observer.md").toFile();
            FxTestUtil.callAndWait(() -> editor.saveAsync(file)).get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(java.nio.file.Files.readString(file.toPath()).contains("Hello"));
            assertFalse(FxTestUtil.callAndWait(editor::isModified));
            FxTestUtil.callAndWait(() -> editor.openAsync(file)).get(30, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(List.of(MarkdownEditor.Lifecycle.SAVED, MarkdownEditor.Lifecycle.OPENED), notifications);
        } finally { FxTestUtil.runAndWait(() -> { editor.removeLifecycleListener(broken); editor.removeLifecycleListener(healthy); }); }
    }

    @Test void inputRuleEndingsRefreshAndPreserveMultiCharacterAndUnicodeInput() throws Exception {
        FxTestUtil.runAndWait(() -> editor.setMarkdown(""));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var control = editor.getControl();
            var original = control.getOnKeyTyped();
            var received = new java.util.ArrayList<String>();
            control.setOnKeyTyped(event -> received.add(event.getCharacter()));
            try (var rules = new EditorInputRules(control, List.of(new InputRule("test.plugin", "()", "!")))) {
                typed(editor, "a");
                typed(editor, "()");
                rules.setRules(List.of(new InputRule("test.plugin", "😀", "yes")));
                typed(editor, "()");
                typed(editor, "😀");
                rules.setRules(List.of());
                typed(editor, "😀");
                assertEquals(List.of("a", "()!", "()", "😀yes", "😀"), received);
            } finally { control.setOnKeyTyped(original); }
        });
    }

    @Test void expandsLiteralInputInOneUndoAndRespectsSelectionAndHostFilters() throws Exception {
        FxTestUtil.runAndWait(() -> editor.setMarkdown("("));
        GuiTestSupport.pulses();
        var original = FxTestUtil.callAndWait(() -> editor.getControl().getOnKeyTyped());
        var rules = FxTestUtil.callAndWait(() -> {
            var model = skin().getViewModel();
            model.setCaretPosition(1); model.setSelection(Selection.UNDEFINED);
            return new EditorInputRules(editor.getControl(), List.of(new InputRule("test.plugin", "()", "!")));
        });
        try {
            FxTestUtil.runAndWait(() -> {
                typed(editor, ")");
                assertEquals("()!", skin().getViewModel().getTextBuffer().getText());
                assertEquals(1, skin().getViewModel().getUndoStackSize());
                editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent());
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var model = skin().getViewModel();
                assertEquals("(", model.getTextBuffer().getText());
                javafx.event.EventHandler<KeyEvent> filter = event -> event.consume();
                editor.getControl().addEventFilter(KeyEvent.KEY_TYPED, filter);
                typed(editor, ")");
                assertEquals("(", model.getTextBuffer().getText());
                editor.getControl().removeEventFilter(KeyEvent.KEY_TYPED, filter);
                model.setSelection(new Selection(0, 1));
                typed(editor, ")");
                assertEquals(")", model.getTextBuffer().getText());
            });
        } finally { FxTestUtil.runAndWait(rules::close); }
        assertSame(original, FxTestUtil.callAndWait(() -> editor.getControl().getOnKeyTyped()));
    }
}
