/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.*;
import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import javafx.beans.value.ChangeListener;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.paint.Color;

/** Host-owned ephemeral rendering, scoped to one plugin/document registration. */
final class EditorPluginPresentation implements AutoCloseable {
    private final RichTextArea control;
    private final String owner;
    private final EditorPluginChanges changes;
    private final Function<WidgetActionEvent, CompletionStage<Void>> dispatch;
    private final Set<String> layers = new HashSet<>();
    private final List<PluginDiagnosticRanges.Range> folded = new ArrayList<>();
    private final ChangeListener<Number> caret = (obs, old, current) -> reveal();
    private final ChangeListener<Selection> selection = (obs, old, current) -> reveal();
    private final ChangeListener<javafx.scene.control.Skin<?>> skinChanged = (obs, old, current) -> updateFolds();
    EditorPluginPresentation(de.richmarkdown.editor.MarkdownEditor editor, String owner, Function<WidgetActionEvent, CompletionStage<Void>> dispatch) {
        this.control = editor.getControl(); this.owner = owner; this.dispatch = dispatch;
        changes = new EditorPluginChanges(editor, () -> { if (!folded.isEmpty()) { folded.clear(); updateFolds(); } });
        control.caretPositionProperty().addListener(caret); control.selectionProperty().addListener(selection);
        control.skinProperty().addListener(skinChanged);
    }
    void overlays(EditorOverlays layer, List<PluginDiagnosticRanges.Range> mapped) {
        String id = owner + ":" + layer.layerId();
        if (!layers.contains(id) && layers.size() >= 16) throw new IllegalArgumentException("Plugin layer budget exceeded");
        var ranges = new ArrayList<EditorPresentation.OverlayRange>();
        for (int i = 0; i < mapped.size(); i++) {
            var range = layer.ranges().get(i); var position = mapped.get(i);
            ranges.add(new EditorPresentation.OverlayRange(position.start(), position.end(), range.priority(),
                    color(range.foreground()), color(range.background()),
                    EditorPresentation.UnderlineStyle.valueOf(range.underlineStyle().name()),
                    range.strikethrough(), range.opacity(), range.tooltip()));
        }
        control.getPresentation().replaceLayer(id, layer.autoShiftOnLocalEdit(), ranges);
        if (ranges.isEmpty()) layers.remove(id); else layers.add(id);
    }
    private static Color color(String value) { return value.isEmpty() ? null : Color.web(value); }
    void widgets(EditorWidgetContribution contribution, List<PluginDiagnosticRanges.Range> mapped) {
        var byParagraph = new HashMap<Integer,List<EditorWidgetContribution.Widget>>();
        for (int i = 0; i < mapped.size(); i++) {
            int position = mapped.get(i).start();
            if (!(control.getSkin() instanceof RichTextAreaSkin skin)) throw new IllegalStateException("Editor skin unavailable");
            var buffer = skin.getViewModel().getTextBuffer();
            if (position != 0 && !buffer.getText(position - 1, position).equals("\n"))
                throw new IllegalArgumentException("Widget position must be a paragraph start");
            byParagraph.computeIfAbsent(position, key -> new ArrayList<>()).add(contribution.widgets().get(i));
        }
        control.getPresentation().setParagraphGraphic(owner, byParagraph.isEmpty() ? null : start -> {
            var widgets = byParagraph.get(start); if (widgets == null) return null;
            var row = new HBox(3);
            for (var widget : widgets) row.getChildren().add(widget(contribution, widget));
            return row;
        });
    }
    private Node widget(EditorWidgetContribution contribution, EditorWidgetContribution.Widget widget) {
        Control node;
        if (widget.kind() == EditorWidgetContribution.Kind.CHECKBOX) {
            var check = new CheckBox(widget.label()); check.setSelected(widget.selected()); node = check;
            if (widget.label().isEmpty()) {
                // The paragraph measures its first line before CSS installs the checkbox skin.
                check.setMinSize(16, 16);
                check.setPrefSize(16, 16);
                check.setMaxSize(16, 16);
                check.setStyle("-fx-font-size: 11px; -fx-label-padding: 0; -fx-padding: 0;");
                HBox.setMargin(check, new javafx.geometry.Insets(0, 2, 0, 3));
            }
            check.setOnAction(action -> clicked(contribution, widget, check, check.isSelected()));
        } else if (widget.kind() == EditorWidgetContribution.Kind.DISCLOSURE) {
            var disclosure = new ToggleButton(); disclosure.setSelected(widget.selected()); node = disclosure;
            disclosure.textProperty().bind(javafx.beans.binding.Bindings.when(disclosure.selectedProperty())
                    .then("\u25be " + widget.label()).otherwise("\u25b8 " + widget.label()));
            disclosure.setOnAction(action -> clicked(contribution, widget, disclosure, disclosure.isSelected()));
        } else if (widget.kind() == EditorWidgetContribution.Kind.BADGE) node = new Label(widget.label());
        else {
            var button = new Button(widget.label()); node = button;
            button.setOnAction(action -> clicked(contribution, widget, button, widget.selected()));
        }
        node.setId("plugin-widget-" + widget.id()); node.getStyleClass().add("rme-plugin-widget");
        node.setAccessibleText(widget.label().isEmpty() ? widget.tooltip() : widget.label()); node.setDisable(!widget.enabled());
        if (!widget.tooltip().isEmpty()) node.setTooltip(new Tooltip(widget.tooltip()));
        return node;
    }
    private void clicked(EditorWidgetContribution contribution, EditorWidgetContribution.Widget widget, Control node, boolean selected) {
        node.setDisable(true);
        try {
            dispatch.apply(new WidgetActionEvent(contribution.documentId(), contribution.revision(), widget.id(), selected))
                    .whenComplete((value, failure) -> javafx.application.Platform.runLater(() -> {
                        if (node instanceof CheckBox check) check.setSelected(widget.selected());
                        if (node instanceof ToggleButton toggle) toggle.setSelected(widget.selected());
                        node.setDisable(!widget.enabled());
                    }));
        } catch (RuntimeException rejected) {
            if (node instanceof CheckBox check) check.setSelected(widget.selected());
            if (node instanceof ToggleButton toggle) toggle.setSelected(widget.selected());
            node.setDisable(!widget.enabled());
        }
    }
    void folds(List<PluginDiagnosticRanges.Range> ranges) { folded.clear(); folded.addAll(ranges); reveal(); updateFolds(); }
    private void reveal() {
        var selected = control.getSelection(); int position = control.getSkin() instanceof RichTextAreaSkin skin ? skin.getViewModel().getCaretPosition() : -1;
        if (folded.removeIf(range -> position >= range.start() && position < range.end()
                || selected != null && selected.isDefined() && selected.getStart() < range.end() && selected.getEnd() >= range.start())) updateFolds();
    }
    private void updateFolds() {
        if (control.getSkin() instanceof RichTextAreaSkin skin) skin.setParagraphVisibility(owner,
                folded.isEmpty() ? null : start -> folded.stream().noneMatch(range -> start >= range.start() && start < range.end()));
    }
    @Override public void close() {
        changes.close();
        control.caretPositionProperty().removeListener(caret); control.selectionProperty().removeListener(selection);
        control.skinProperty().removeListener(skinChanged);
        layers.forEach(control.getPresentation()::clearLayer); layers.clear();
        control.getPresentation().setParagraphGraphic(owner, null); folded.clear(); updateFolds();
    }
}
