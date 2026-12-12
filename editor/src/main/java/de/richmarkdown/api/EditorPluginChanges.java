/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextArea;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.TextBuffer;
import com.gluonhq.richtextarea.viewmodel.RichTextAreaViewModel;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.application.Platform;
import javafx.beans.InvalidationListener;
import javafx.beans.value.ChangeListener;
import javafx.scene.control.Skin;
import java.util.function.Consumer;

/** Observes native edits only for an opted-in host, without exporting a document per keystroke. */
final class EditorPluginChanges implements AutoCloseable {
    private final MarkdownEditor editor;
    private final RichTextArea control;
    private final Runnable changed;
    private final Runnable facadeChanged = this::schedule;
    private final Consumer<TextBuffer.Event> contentChanged = event -> schedule();
    private final InvalidationListener metadataChanged = observable -> schedule();
    private final ChangeListener<TextBuffer> bufferChanged = (observable, previous, current) -> {
        attachBuffer(current);
        schedule();
    };
    private final ChangeListener<Skin<?>> skinChanged = (observable, previous, current) -> {
        attachSkin(current);
        schedule();
    };
    private RichTextAreaViewModel model;
    private TextBuffer buffer;
    private boolean pending;
    private boolean closed;

    EditorPluginChanges(MarkdownEditor editor, Runnable changed) {
        EditorPane.checkThread();
        this.editor = editor;
        this.control = editor.getControl();
        this.changed = changed;
        editor.addChangeListener(facadeChanged);
        control.skinProperty().addListener(skinChanged);
        control.editableProperty().addListener(metadataChanged);
        control.pageFormatProperty().addListener(metadataChanged);
        control.headersFootersProperty().addListener(metadataChanged);
        attachSkin(control.getSkin());
    }

    private void attachSkin(Skin<?> skin) {
        if (model != null) model.textBufferProperty().removeListener(bufferChanged);
        model = skin instanceof RichTextAreaSkin rich ? rich.getViewModel() : null;
        attachBuffer(model == null ? null : model.textBufferProperty().get());
        if (model != null) model.textBufferProperty().addListener(bufferChanged);
    }

    private void attachBuffer(TextBuffer current) {
        if (buffer == current) return;
        if (buffer != null) buffer.removeChangeListener(contentChanged);
        buffer = current;
        if (buffer != null) buffer.addChangeListener(contentChanged);
    }

    private void schedule() {
        if (closed || pending) return;
        pending = true;
        // Buffer events may describe intermediate pieces of one native transaction.
        Platform.runLater(() -> {
            pending = false;
            if (!closed) changed.run();
        });
    }

    @Override public void close() {
        EditorPane.checkThread();
        if (closed) return;
        closed = true;
        editor.removeChangeListener(facadeChanged);
        control.skinProperty().removeListener(skinChanged);
        control.editableProperty().removeListener(metadataChanged);
        control.pageFormatProperty().removeListener(metadataChanged);
        control.headersFootersProperty().removeListener(metadataChanged);
        attachSkin(null);
    }
}
