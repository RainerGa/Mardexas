/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import javafx.scene.Scene;
import javafx.scene.control.CheckBox;
import javafx.stage.Stage;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginPresentationTest {
    private MarkdownEditor editor;
    private EditorPluginSession session;
    private Stage stage;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); stage = new Stage(); stage.setScene(new Scene(editor.getControl(), 800, 500)); stage.show();
            editor.replaceDocument(new Document("first\ntarget\nlast"));
            session = new EditorPluginSession(editor, Set.of("document.read", "editor.overlays", "editor.widgets", "editor.folding"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    private DocumentSnapshot snapshot() throws Exception { return session.readDocument(session.documentId()).toCompletableFuture().get(5, TimeUnit.SECONDS); }
    private static void done(CompletionStage<?> value) throws Exception { value.toCompletableFuture().get(5, TimeUnit.SECONDS); }
    private static EditorOverlays.Range overlay(int from, int to) {
        return new EditorOverlays.Range(from, to, 1, "#ff0000", "#ffff00", EditorOverlays.UnderlineStyle.WAVE, true, .8, "note");
    }
    @Test void visualsDoNotMutateDocumentHistoryRevisionOrModifiedAndCleanupRestoresVisibility() throws Exception {
        var before = snapshot();
        var document = FxTestUtil.callAndWait(editor::getDocumentSnapshot);
        int undo = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        boolean modified = FxTestUtil.callAndWait(editor::isModified);
        done(session.replaceOverlays(new EditorOverlays(before.documentId(), before.revision(), "lint", false, List.of(overlay(6, 12)))));
        done(session.replaceFoldRanges(new EditorFoldRanges(before.documentId(), before.revision(), List.of(new EditorFoldRanges.Range(6, 13)))));
        GuiTestSupport.pulses();
        assertEquals(before, snapshot());
        FxTestUtil.runAndWait(() -> {
            assertSame(document, editor.getDocumentSnapshot()); assertEquals(modified, editor.isModified());
            var skin = (RichTextAreaSkin) editor.getControl().getSkin();
            assertEquals(undo, skin.getViewModel().getUndoStackSize());
            assertEquals(List.of(0, 13), skin.getVisibleParagraphStarts());
            skin.setParagraphVisibility("other", start -> start != 13);
            session.close(); assertEquals(List.of(0, 6), skin.getVisibleParagraphStarts());
            assertTrue(editor.getControl().getPresentation().ranges(0, 100).isEmpty());
            skin.setParagraphVisibility("other", null);
        });
    }
    @Test void unlabeledCheckboxStaysOnTheFirstLineBeforeSkinMeasurement() throws Exception {
        var before = snapshot();
        done(session.replaceWidgets(new EditorWidgetContribution(before.documentId(), before.revision(), List.of(
                new EditorWidgetContribution.Widget("todo", 0, EditorWidgetContribution.Kind.CHECKBOX, "", true, true, "toggle")))));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var control = editor.getControl();
            var box = control.lookup("#plugin-widget-todo").lookup(".box");
            var first = control.lookupAll("Text").stream()
                    .filter(node -> node instanceof javafx.scene.text.Text text && text.getText().startsWith("first"))
                    .findFirst().orElseThrow();
            var line = first.localToScene(first.getLayoutBounds());
            var bounds = box.localToScene(box.getLayoutBounds());
            assertTrue(bounds.getWidth() > 0 && bounds.getHeight() > 0);
            assertTrue(bounds.getMinX() >= control.localToScene(control.getLayoutBounds()).getMinX());
            assertTrue(bounds.getMaxX() <= line.getMinX());
            assertEquals(line.getCenterY(), bounds.getCenterY(), 3.0);
        });
    }

    @Test void widgetDispatchIsRevisionBoundAndCaretRevealsFold() throws Exception {
        var before = snapshot(); var clicks = new LinkedBlockingQueue<WidgetActionEvent>();
        FxTestUtil.runAndWait(() -> session.setWidgetHandler(event -> { clicks.add(event); return CompletableFuture.completedFuture(null); }));
        done(session.replaceWidgets(new EditorWidgetContribution(before.documentId(), before.revision(), List.of(
                new EditorWidgetContribution.Widget("todo", 0, EditorWidgetContribution.Kind.CHECKBOX, "done", false, true, "toggle"),
                new EditorWidgetContribution.Widget("expand", 0, EditorWidgetContribution.Kind.DISCLOSURE, "chapter", false, true, "expand")))));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> ((CheckBox) editor.getControl().lookup("#plugin-widget-todo")).fire());
        var click = clicks.poll(3, TimeUnit.SECONDS); assertNotNull(click); assertEquals(before.revision(), click.revision()); assertTrue(click.selected());
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var disclosure = (javafx.scene.control.ToggleButton) editor.getControl().lookup("#plugin-widget-expand");
            assertTrue(disclosure.getText().startsWith("\u25b8")); disclosure.fire();
            assertTrue(disclosure.getText().startsWith("\u25be"));
        });
        var expand = clicks.poll(3, TimeUnit.SECONDS); assertNotNull(expand); assertEquals("expand", expand.widgetId()); assertTrue(expand.selected());
        done(session.replaceFoldRanges(new EditorFoldRanges(before.documentId(), before.revision(), List.of(new EditorFoldRanges.Range(6, 13)))));
        FxTestUtil.runAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().setSelection(new Selection(7, 8)));
        FxTestUtil.runAndWait(() -> assertEquals(List.of(0, 6, 13), ((RichTextAreaSkin) editor.getControl().getSkin()).getVisibleParagraphStarts()));
        assertEquals(before, snapshot());
        assertThrows(ExecutionException.class, () -> done(session.replaceOverlays(new EditorOverlays(before.documentId(), before.revision() + 1, "lint", false, List.of(overlay(0, 5))))));
        assertThrows(ExecutionException.class, () -> done(session.replaceWidgets(new EditorWidgetContribution("foreign", before.revision(), List.of()))));
    }
}
