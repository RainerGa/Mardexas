/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import javafx.scene.Scene;
import javafx.scene.input.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class EditorInputHooksTest {
    private MarkdownEditor editor; private EditorPluginSession session; private Stage window;
    @TempDir Path directory;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); window = new Stage(); window.setScene(new Scene(editor.getControl(), 800, 500)); window.show();
            editor.replaceDocument(new Document("todo"));
            session = new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.paragraphs", "input.rules.v2", "editor.keyhooks", "editor.interactions", "document.lifecycle.hooks"));
        }); GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); window.hide(); }); }
    private static <T> T done(CompletionStage<T> stage) throws Exception { return stage.toCompletableFuture().get(8, TimeUnit.SECONDS); }
    private EditorHooks.Registration registration(Set<EditorHooks.Lifecycle> hooks, EditorHooks.TimeoutPolicy policy) {
        return new EditorHooks.Registration(session.documentId(), List.of(), List.of(new EditorHooks.Pattern("todo", false, true)), Set.of(EditorHooks.Key.ENTER), false, hooks, 100, policy);
    }
    @Test void willSaveCleanupCompletesBeforeSnapshotAndVetoDoesNotWrite() throws Exception {
        var calls = new AtomicInteger();
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> {
            calls.incrementAndGet();
            return session.applyEdit(new DocumentEdit(request.documentId(), request.revision(), List.of(new TextEdit(0, 4, "clean"))))
                    .thenApply(revision -> new EditorHooks.Result(true, true, "", ""));
        }));
        done(session.registerHooks(registration(Set.of(EditorHooks.Lifecycle.WILL_SAVE), EditorHooks.TimeoutPolicy.BLOCK)));
        Path target = directory.resolve("saved.md"); done(FxTestUtil.callAndWait(() -> editor.saveAsync(target.toFile())));
        assertTrue(Files.readString(target).contains("clean")); assertEquals(1, calls.get());
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> CompletableFuture.completedFuture(new EditorHooks.Result(true, false, "Do not save", ""))));
        Path denied = directory.resolve("denied.md"); assertThrows(ExecutionException.class, () -> done(FxTestUtil.callAndWait(() -> editor.saveAsync(denied.toFile())))); assertFalse(Files.exists(denied));
    }
    @Test void timeoutPolicyAndPasteTransformAreAppliedAndCloseDisposesHooks() throws Exception {
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> new CompletableFuture<>()));
        done(session.registerHooks(registration(Set.of(EditorHooks.Lifecycle.WILL_SAVE), EditorHooks.TimeoutPolicy.ALLOW)));
        done(FxTestUtil.callAndWait(() -> editor.saveAsync(directory.resolve("allowed.md").toFile())));
        done(session.registerHooks(registration(Set.of(EditorHooks.Lifecycle.WILL_SAVE), EditorHooks.TimeoutPolicy.BLOCK)));
        assertThrows(ExecutionException.class, () -> done(FxTestUtil.callAndWait(() -> editor.saveAsync(directory.resolve("blocked.md").toFile()))));
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> CompletableFuture.completedFuture(new EditorHooks.Result(true, true, "", request.text().toUpperCase(java.util.Locale.ROOT)))));
        done(session.registerHooks(registration(Set.of(EditorHooks.Lifecycle.PASTE_TRANSFORM), EditorHooks.TimeoutPolicy.BLOCK)));
        assertEquals("ABC", done(FxTestUtil.callAndWait(() -> editor.beforeAction(MarkdownEditor.BeforeAction.PASTE_TRANSFORM, "abc"))));
        FxTestUtil.runAndWait(session::close);
        assertEquals("abc", done(FxTestUtil.callAndWait(() -> editor.beforeAction(MarkdownEditor.BeforeAction.PASTE_TRANSFORM, "abc"))));
    }
    @Test void contextualEnterIsHandledAndDeclineReplaysDefaultOnlyInsideContext() throws Exception {
        var calls = new AtomicInteger();
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> {
            calls.incrementAndGet(); return CompletableFuture.completedFuture(new EditorHooks.Result(true, true, "", ""));
        }));
        done(session.registerHooks(registration(Set.of(), EditorHooks.TimeoutPolicy.ALLOW)));
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); vm.setCaretPosition(4);
            editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        }); GuiTestSupport.pulses();
        assertEquals(1, calls.get()); assertEquals("todo", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }));
        FxTestUtil.runAndWait(() -> editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false)));
        GuiTestSupport.pulses(); assertEquals(2, calls.get()); assertEquals("todo\n", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> {
            editor.replaceDocument(new Document("plain")); ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().setCaretPosition(5);
            editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        }); GuiTestSupport.pulses(); assertEquals(2, calls.get());
    }
    @Test void declinedReplayBypassesOtherPluginFiltersAndRunsDefaultOnce() throws Exception {
        var first = new AtomicInteger(); var second = new AtomicInteger();
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> { first.incrementAndGet(); return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }));
        var registration = registration(Set.of(), EditorHooks.TimeoutPolicy.ALLOW);
        done(session.registerHooks(registration));
        var other = FxTestUtil.callAndWait(() -> new EditorInputHooks(editor, registration, key -> { second.incrementAndGet(); return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }, widget -> { }));
        try {
            FxTestUtil.runAndWait(() -> {
                ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().setCaretPosition(4);
                editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            });
            GuiTestSupport.pulses();
            assertEquals("todo\n", done(session.readDocument(session.documentId())).text());
            assertEquals(1, first.get()); assertEquals(0, second.get());
        } finally { FxTestUtil.runAndWait(other::close); }
    }
    @Test void timedOutKeyReplaysDefaultEvenWhenThePluginIsDisposed() throws Exception {
        var pending = new CompletableFuture<EditorHooks.Result>();
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> pending));
        done(session.registerHooks(registration(Set.of(), EditorHooks.TimeoutPolicy.ALLOW)));
        FxTestUtil.runAndWait(() -> {
            ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().setCaretPosition(4);
            editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
            session.close();
        });
        GuiTestSupport.awaitCondition(() -> editor.getDocumentSnapshot().getText().equals("todo\n"), "Timed-out Enter must retain its default action after disposal");
        pending.complete(new EditorHooks.Result(true, true, "", ""));
        GuiTestSupport.pulses(); assertEquals("todo\n", FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
    }
    @Test void timedOutInteractionRetainsDefaultAfterDisposal() throws Exception {
        var calls = new AtomicInteger(); var pending = new CompletableFuture<EditorHooks.Result>();
        FxTestUtil.runAndWait(() -> {
            session.setHookHandler(request -> pending);
            editor.getControl().getPresentation().setParagraphGraphic("fallback-test", start -> {
                var label = new javafx.scene.control.Label("link"); label.setId("fallback-link");
                label.getProperties().put("rta.link", "https://example.org");
                label.setOnMouseClicked(event -> calls.incrementAndGet()); return label;
            });
        });
        done(session.registerHooks(new EditorHooks.Registration(session.documentId(), List.of(), List.of(), Set.of(), true, Set.of(), 100, EditorHooks.TimeoutPolicy.ALLOW)));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var label = editor.getControl().lookup("#fallback-link"); assertNotNull(label);
            label.fireEvent(new MouseEvent(MouseEvent.MOUSE_CLICKED, 1, 1, 1, 1, MouseButton.PRIMARY, 1, false, false, false, false, false, false, false, false, false, true, null));
            assertEquals(0, calls.get()); session.close();
        });
        GuiTestSupport.awaitCondition(() -> calls.get() == 1, "Timed-out link must retain its default action after disposal");
        pending.complete(new EditorHooks.Result(true, true, "", "")); GuiTestSupport.pulses(); assertEquals(1, calls.get());
        FxTestUtil.runAndWait(() -> editor.getControl().getPresentation().setParagraphGraphic("fallback-test", null));
    }
    @Test void hookPositionUsesExportedUtf16AfterAtomicEmoji() throws Exception {
        var position = new AtomicInteger(-1);
        FxTestUtil.runAndWait(() -> {
            editor.replaceDocument(new Document("😀todo"));
            session.setHookHandler(request -> { position.set(request.position()); return CompletableFuture.completedFuture(new EditorHooks.Result(true, true, "", "")); });
        });
        done(session.registerHooks(new EditorHooks.Registration(session.documentId(), List.of(), List.of(new EditorHooks.Pattern("todo", false, false)), Set.of(EditorHooks.Key.ENTER), false, Set.of(), 100, EditorHooks.TimeoutPolicy.ALLOW)));
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); model.setCaretPosition(model.getTextLength());
            editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
        }); GuiTestSupport.pulses(); assertEquals(6, position.get());
    }
    @Test void willCloseVetoUsesTheSameBoundedLifecycleContract() throws Exception {
        FxTestUtil.runAndWait(() -> session.setHookHandler(request -> CompletableFuture.completedFuture(new EditorHooks.Result(true, false, "Review first", ""))));
        done(session.registerHooks(registration(Set.of(EditorHooks.Lifecycle.WILL_CLOSE), EditorHooks.TimeoutPolicy.BLOCK)));
        assertThrows(ExecutionException.class, () -> done(FxTestUtil.callAndWait(() -> editor.beforeAction(MarkdownEditor.BeforeAction.WILL_CLOSE, ""))));
        FxTestUtil.runAndWait(session::close);
        assertEquals("", done(FxTestUtil.callAndWait(() -> editor.beforeAction(MarkdownEditor.BeforeAction.WILL_CLOSE, ""))));
    }
    @Test void emptyPrefixReplacementAppliesParagraphStyleAndUndoTogether() throws Exception {
        var style = new DocumentParagraphFormatting.Style(null, null, DocumentParagraphFormatting.ListStyle.BULLETED, 1, null, null, null, null, null);
        var rule = new EditorHooks.InputRule("bullet", new EditorHooks.Pattern("- ", false, true), new EditorHooks.Action("", style, null, null));
        done(session.registerHooks(new EditorHooks.Registration(session.documentId(), List.of(rule), List.of(), Set.of(), false, Set.of(), 100, EditorHooks.TimeoutPolicy.ALLOW)));
        for (String original : List.of("-suffix", "-")) {
            FxTestUtil.runAndWait(() -> {
                editor.replaceDocument(new Document(original));
                var model = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); model.setCaretPosition(1); int undo = model.getUndoStackSize();
                editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, " ", " ", KeyCode.UNDEFINED, false, false, false, false));
                var result = editor.getDocumentSnapshot(); assertEquals(original.substring(1), result.getText());
                assertEquals(com.gluonhq.richtextarea.model.ParagraphDecoration.GraphicType.BULLETED_LIST, result.getDecorations().getFirst().getParagraphDecoration().getGraphicType());
                assertEquals(undo + 1, model.getUndoStackSize()); assertTrue(model.undoImmediately()); assertEquals(original, editor.getDocumentSnapshot().getText());
            });
        }
    }
    @Test void hostPatternExpansionUsesNoCallbackAndCreatesOneUndoStep() throws Exception {
        var calls = new AtomicInteger(); FxTestUtil.runAndWait(() -> { editor.replaceDocument(new Document("abc")); session.setHookHandler(request -> { calls.incrementAndGet(); return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }); });
        var rule = new EditorHooks.InputRule("expand", new EditorHooks.Pattern("abc ", false, true), new EditorHooks.Action("expanded ", null, null, null));
        done(session.registerHooks(new EditorHooks.Registration(session.documentId(), List.of(rule), List.of(), Set.of(), false, Set.of(), 100, EditorHooks.TimeoutPolicy.ALLOW)));
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); model.setCaretPosition(3); int undo = model.getUndoStackSize();
            editor.getControl().fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, " ", " ", KeyCode.UNDEFINED, false, false, false, false));
            assertEquals("expanded ", editor.getDocumentSnapshot().getText()); assertEquals(undo + 1, model.getUndoStackSize()); assertTrue(model.undoImmediately()); assertEquals("abc", editor.getDocumentSnapshot().getText());
        }); assertEquals(0, calls.get());
    }
}
