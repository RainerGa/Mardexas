/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.*;
import com.gluonhq.richtextarea.model.TextBuffer;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.function.Consumer;
import javafx.animation.PauseTransition;
import javafx.beans.value.ChangeListener;
import javafx.util.Duration;

/** Coalesces bounded native deltas without copying document text on individual keystrokes. */
final class EditorPluginEventsV2 implements AutoCloseable {
    private final MarkdownEditor editor;
    private final EditorPluginSession session;
    private final Consumer<DocumentEventV2> sink;
    private final List<DocumentEventV2.TextDelta> deltas = new ArrayList<>();
    private final PauseTransition throttle = new PauseTransition(Duration.millis(100));
    private TextBuffer buffer;
    private final java.util.EnumSet<DocumentEventV2.Kind> pending = java.util.EnumSet.noneOf(DocumentEventV2.Kind.class);
    private com.gluonhq.richtextarea.viewmodel.RichTextAreaViewModel model;
    private final ChangeListener<TextBuffer> bufferChanged = (obs, old, current) -> attachBuffer(current);
    private int publishedLength;
    private long publishedRevision = -1;
    private boolean overflow;
    private final Consumer<TextBuffer.Event> changed = this::changed;
    private final ChangeListener<Number> caret = (obs, old, value) -> schedule(DocumentEventV2.Kind.CARET_MOVED);
    private final ChangeListener<Selection> selection = (obs, old, value) -> schedule(DocumentEventV2.Kind.SELECTION_CHANGED);
    private final ChangeListener<javafx.scene.control.Skin<?>> skin = (obs, old, value) -> attach();
    private final Runnable facade = () -> {
        attach();
        schedule(DocumentEventV2.Kind.CHANGED);
    };
    EditorPluginEventsV2(MarkdownEditor editor, EditorPluginSession session, Consumer<DocumentEventV2> sink) {
        this.editor = editor; this.session = session; this.sink = sink;
        throttle.setOnFinished(event -> flush());
        editor.getControl().caretPositionProperty().addListener(caret); editor.getControl().selectionProperty().addListener(selection);
        editor.getControl().skinProperty().addListener(skin); editor.addChangeListener(facade); attach(); emit(DocumentEventV2.Kind.OPENED);
    }
    private void attach() {
        if (model != null) model.textBufferProperty().removeListener(bufferChanged);
        model = editor.getControl().getSkin() instanceof RichTextAreaSkin rich ? rich.getViewModel() : null;
        attachBuffer(model == null ? null : model.getTextBuffer());
        if (model != null) model.textBufferProperty().addListener(bufferChanged);
    }
    private void attachBuffer(TextBuffer current) {
        if (current == buffer) return;
        if (buffer != null) buffer.removeChangeListener(changed);
        buffer = current;
        if (buffer != null) buffer.addChangeListener(changed);
        if (publishedRevision >= 0) {
            overflow = true;
            deltas.clear();
            schedule(DocumentEventV2.Kind.CHANGED);
        }
    }
    private void changed(TextBuffer.Event event) {
        if (deltas.size() == 256) { overflow = true; deltas.clear(); }
        if (!overflow) {
            if (event instanceof TextBuffer.InsertEvent insert) deltas.add(new DocumentEventV2.TextDelta(insert.getExportedPosition(), 0, insert.getExportedLength()));
            else if (event instanceof TextBuffer.DeleteEvent delete) deltas.add(new DocumentEventV2.TextDelta(delete.getExportedPosition(), delete.getExportedLength(), 0));
            else if (event instanceof TextBuffer.DecorateEvent decorate
                    && !(decorate.getDecoration() instanceof com.gluonhq.richtextarea.model.ImageDecoration)) {
                int start = buffer.getExportedPosition(decorate.getStart());
                int length = buffer.getExportedPosition(decorate.getEnd()) - start;
                deltas.add(new DocumentEventV2.TextDelta(start, length, length));
            }
        }
        schedule(DocumentEventV2.Kind.CHANGED);
    }
    private void schedule(DocumentEventV2.Kind kind) {
        pending.add(kind);
        if (throttle.getStatus() != javafx.animation.Animation.Status.RUNNING) throttle.playFromStart();
    }
    private void flush() {
        var kinds = java.util.EnumSet.copyOf(pending); pending.clear();
        for (var kind : kinds) emit(kind);
    }
    void emit(DocumentEventV2.Kind kind) { sink.accept(capture(kind)); }
    DocumentEventV2 capture(DocumentEventV2.Kind kind) {
        if (kind != DocumentEventV2.Kind.CHANGED && pending.contains(DocumentEventV2.Kind.CHANGED)) flush();
        var state = session.eventSnapshotV2();
        int position = Math.max(0, editor.getControl().getCaretPosition());
        var selected = editor.getControl().getSelection();
        int start = position, end = position;
        if (buffer != null && selected != null && selected.isDefined()) {
            start = buffer.getExportedPosition(selected.getStart()); end = buffer.getExportedPosition(selected.getEnd());
        }
        var changes = kind == DocumentEventV2.Kind.CHANGED ? overflow
                ? List.of(new DocumentEventV2.TextDelta(0, publishedLength, state.text().length())) : List.copyOf(deltas) : List.<DocumentEventV2.TextDelta>of();
        var event = new DocumentEventV2(state.documentId(), state.revision(), kind, changes, position, start, end, publishedRevision);
        if (kind == DocumentEventV2.Kind.CHANGED || kind == DocumentEventV2.Kind.OPENED) {
            deltas.clear(); overflow = false; publishedLength = state.text().length(); publishedRevision = state.revision();
        }
        return event;
    }
    @Override public void close() {
        throttle.stop(); throttle.setOnFinished(null);
        if (buffer != null) buffer.removeChangeListener(changed);
        if (model != null) model.textBufferProperty().removeListener(bufferChanged);
        pending.clear();
        editor.getControl().caretPositionProperty().removeListener(caret); editor.getControl().selectionProperty().removeListener(selection);
        editor.getControl().skinProperty().removeListener(skin); editor.removeChangeListener(facade); deltas.clear();
    }
}
