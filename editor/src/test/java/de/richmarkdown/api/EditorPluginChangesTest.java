/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.PieceTable;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Real model transactions, listener replacement and disposal without timing-dependent snapshots. */
class EditorPluginChangesTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void followsSkinAndBufferReplacementAndCancelsPendingCallbacksOnClose() throws Exception {
        var editor = FxTestUtil.callAndWait(MarkdownEditor::new);
        List<String> notifications = new ArrayList<>();
        var changes = FxTestUtil.callAndWait(() -> new EditorPluginChanges(editor,
                () -> notifications.add(editor.getControl().getSkin() == null ? "unavailable"
                        : editor.getDocumentSnapshot().getText())));
        var stage = FxTestUtil.callAndWait(() -> {
            var window = new Stage(); window.setScene(new Scene(editor.getControl(), 800, 500)); window.show(); return window;
        });
        try {
            GuiTestSupport.pulses();
            var oldBuffer = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getTextBuffer());
            FxTestUtil.runAndWait(() -> {
                notifications.clear();
                var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
                model.setTextBuffer(new PieceTable(new Document("new buffer")));
                // Multiple events in one transaction must expose only its committed result.
                model.getTextBuffer().delete(0, 3); model.getTextBuffer().insert("NEW", 0);
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> assertEquals(List.of("NEW buffer"), notifications));
            FxTestUtil.runAndWait(() -> {
                notifications.clear(); oldBuffer.append("detached");
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> assertTrue(notifications.isEmpty(), "Old buffers must release host observers"));
            // Removing a skin must detach its model even before a new skin becomes ready.
            FxTestUtil.runAndWait(() -> editor.getControl().setSkin(null));
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                notifications.clear();
                var replacement = new PieceTable(new Document("detached model"));
                // An edit already queued for notification must be harmless after close.
                editor.getControl().setSkin(new RichTextAreaSkin(editor.getControl()) { });
                var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
                model.setTextBuffer(replacement);
                changes.close(); changes.close();
                replacement.append(" after close"); oldBuffer.append(" after close");
                editor.getControl().setEditable(false);
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> assertTrue(notifications.isEmpty(), "Disposal must cancel queued and future notifications"));
        } finally { FxTestUtil.runAndWait(() -> { changes.close(); stage.hide(); }); }
    }
}
