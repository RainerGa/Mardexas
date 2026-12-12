/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.DocumentAttributes;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.i18n.I18n;
import javafx.beans.InvalidationListener;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.layout.VBox;

/** Host-owned review navigation; displayed text never executes plugin content. */
final class EditorAnnotationsPane extends VBox implements AutoCloseable {
    private final MarkdownEditor editor;
    private final ListView<DocumentAttributes.Annotation> list = new ListView<>();
    private final InvalidationListener changed = ignored -> refresh();
    EditorAnnotationsPane(MarkdownEditor editor) {
        super(6); this.editor = editor;
        getChildren().addAll(new Label(I18n.text("plugins.annotations")), list);
        getStyleClass().add("rme-plugin-annotations");
        list.setAccessibleText(I18n.text("plugins.annotations")); list.setPrefHeight(220);
        list.setCellFactory(view -> new ListCell<>() {
            @Override protected void updateItem(DocumentAttributes.Annotation item, boolean empty) {
                super.updateItem(item, empty); setText(empty || item == null ? null : item.kind() + " · " + item.text());
            }
        });
        list.getSelectionModel().selectedItemProperty().addListener((obs, previous, annotation) -> {
            if (annotation == null || !(editor.getControl().getSkin() instanceof RichTextAreaSkin skin)) return;
            var selection = skin.getViewModel().getTextBuffer().getInternalSelection(new Selection(annotation.start(), annotation.end()));
            if (selection.isDefined()) { skin.getViewModel().setSelection(selection); skin.getViewModel().setCaretPosition(selection.getEnd()); }
        });
        managedProperty().bind(visibleProperty());
        editor.getControl().documentAttributesProperty().addListener(changed); refresh();
    }
    private void refresh() {
        var annotations = editor.getControl().getDocumentAttributes().annotations();
        list.getItems().setAll(annotations); setVisible(!annotations.isEmpty());
    }
    @Override public void close() {
        editor.getControl().documentAttributesProperty().removeListener(changed); list.getItems().clear(); managedProperty().unbind();
    }
}
