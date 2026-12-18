/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.function.*;
import javafx.animation.PauseTransition;
import javafx.beans.property.SimpleStringProperty;
import javafx.geometry.Insets;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.util.Duration;

/** Converts bounded SDK data into native accessible controls. No plugin classes, markup or styles are evaluated. */
final class PluginUiRenderer implements AutoCloseable {
    private final Map<String,Supplier<String>> inputs = new LinkedHashMap<>();
    private final List<BooleanSupplier> validators = new ArrayList<>();
    private final PauseTransition throttle = new PauseTransition(Duration.millis(150));
    private final BiConsumer<String,Map<String,String>> events;
    private String pending;
    private long lastAction;
    private boolean closed;
    private Runnable validityChanged = () -> { };
    PluginUiRenderer(BiConsumer<String,Map<String,String>> events) {
        this.events = events;
        throttle.setOnFinished(event -> { if (!closed && pending != null) { String id = pending; pending = null; if (valid()) events.accept(id, values()); } });
    }
    void onValidityChanged(Runnable action) { validityChanged = action; }
    Map<String,String> values() {
        var result = new LinkedHashMap<String,String>(); inputs.forEach((id, read) -> result.put(id, read.get())); return Map.copyOf(result);
    }
    boolean valid() {
        return validators.stream().allMatch(BooleanSupplier::getAsBoolean)
                && inputs.entrySet().stream().mapToLong(entry -> entry.getKey().length() + entry.getValue().get().length()).sum() <= 262144;
    }
    private void emit(String id, Map<String,String> values) {
        long now = System.nanoTime();
        if (closed || now - lastAction < 100_000_000L) return;
        lastAction = now; events.accept(id, values);
    }
    private void changed(String id) { pending = id; validityChanged.run(); throttle.playFromStart(); }
    Node render(UiNode node) {
        Node result = switch (node.kind()) {
            case VBOX -> {
                var column = new VBox(8, node.children().stream().map(this::render).toArray(Node[]::new));
                column.getChildren().stream().filter(ScrollPane.class::isInstance)
                        .forEach(child -> VBox.setVgrow(child, Priority.ALWAYS));
                yield column;
            }
            case HBOX -> new HBox(8, node.children().stream().map(this::render).toArray(Node[]::new));
            case GRID -> {
                var grid = new GridPane(); grid.setHgap(8); grid.setVgap(8);
                for (int i = 0; i < node.children().size(); i++) grid.add(render(node.children().get(i)), i % 2, i / 2);
                yield grid;
            }
            case SCROLL -> { var scroll = new ScrollPane(node.children().isEmpty() ? null : render(node.children().getFirst())); scroll.setFitToWidth(true); yield scroll; }
            case TABS -> {
                var tabs = new TabPane(); for (var child : node.children()) { var tab = new Tab(child.label(), render(child)); tab.setClosable(false); tabs.getTabs().add(tab); } yield tabs;
            }
            case LABEL, BADGE -> { var label = new Label(node.label()); label.setWrapText(true); yield label; }
            case PROGRESS -> new ProgressBar(Double.parseDouble(node.value()));
            case SEPARATOR -> new Separator();
            case CODE_PREVIEW -> { var text = new TextArea(node.value()); text.setEditable(false); text.setWrapText(false); text.setPrefRowCount(6); yield text; }
            case TEXT_FIELD, TEXT_AREA -> {
                TextInputControl input = node.kind() == UiNode.Kind.TEXT_FIELD ? new TextField(node.value()) : new TextArea(node.value());
                input.setPromptText(node.label());
                input.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= 16384 ? change : null));
                inputs.put(node.id(), input::getText); validators.add(() -> !node.required() || !input.getText().isBlank());
                input.textProperty().addListener((obs, old, value) -> changed(node.id())); yield input;
            }
            case CHECK_BOX -> {
                var check = new CheckBox(node.label()); check.setWrapText(true); check.setSelected(Boolean.parseBoolean(node.value()));
                inputs.put(node.id(), () -> Boolean.toString(check.isSelected()));
                check.setOnAction(action -> {
                    validityChanged.run();
                    if (!closed && valid()) events.accept(node.id(), values());
                });
                yield check;
            }
            case COMBO_BOX -> {
                var combo = new ComboBox<String>(javafx.collections.FXCollections.observableArrayList(node.options())); combo.setValue(node.value());
                inputs.put(node.id(), () -> Objects.requireNonNullElse(combo.getValue(), ""));
                validators.add(() -> !node.required() || combo.getValue() != null && !combo.getValue().isBlank());
                combo.setOnAction(action -> changed(node.id())); yield combo;
            }
            case DATE_PICKER -> {
                var picker = new DatePicker(node.value().isEmpty() ? null : java.time.LocalDate.parse(node.value()));
                picker.setEditable(false);
                picker.setPromptText(node.label());
                picker.setPrefWidth(160);
                picker.setMinWidth(125);
                inputs.put(node.id(), () -> Objects.toString(picker.getValue(), ""));
                validators.add(() -> (!node.required() || picker.getValue() != null)
                        && (picker.getValue() == null || picker.getValue().toString().length() == 10));
                picker.valueProperty().addListener((_, _, _) -> {
                    validityChanged.run();
                    if (!closed && valid()) events.accept(node.id(), values());
                });
                yield picker;
            }
            case SPIN_INTEGER -> {
                var spinner = new Spinner<Integer>(node.min(), node.max(), Integer.parseInt(node.value()));
                inputs.put(node.id(), () -> spinner.getValue().toString()); spinner.valueProperty().addListener((obs, old, value) -> changed(node.id())); yield spinner;
            }
            case BUTTON -> { var button = new Button(node.label()); button.setWrapText(true); button.setOnAction(action -> { if (!closed && valid()) emit(node.id(), values()); }); yield button; }
            case LIST_VIEW -> {
                var list = new ListView<String>(javafx.collections.FXCollections.observableArrayList(node.options())); list.setPrefHeight(180);
                list.getSelectionModel().selectedItemProperty().addListener((obs, old, value) -> {
                    if (value != null && !closed) emit(node.id(), Map.of("selected", value));
                }); yield list;
            }
            case TABLE_VIEW -> table(node);
        };
        result.setId("plugin-ui-" + node.id()); result.setAccessibleText(node.label());
        result.getStyleClass().add("rme-plugin-ui"); result.setDisable(!node.enabled()); result.setVisible(node.visible());
        result.managedProperty().bind(result.visibleProperty());
        if (result instanceof Region region) { region.setMaxWidth(Double.MAX_VALUE); }
        return result;
    }
    private Node table(UiNode node) {
        var source = javafx.collections.FXCollections.observableArrayList(node.rows());
        var filtered = new javafx.collections.transformation.FilteredList<>(source);
        var sorted = new javafx.collections.transformation.SortedList<>(filtered);
        var table = new TableView<UiNode.Row>(sorted); sorted.comparatorProperty().bind(table.comparatorProperty());
        for (var column : node.columns()) {
            var view = new TableColumn<UiNode.Row,String>(column.label());
            view.setCellValueFactory(value -> new SimpleStringProperty(value.getValue().cells().getOrDefault(column.id(), "")));
            view.setSortable(column.sortable()); table.getColumns().add(view);
        }
        table.setPrefHeight(220); table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
        table.setOnMouseClicked(event -> { if (event.getClickCount() == 2) rowAction(node.id(), table); });
        table.setOnKeyPressed(event -> { if (event.getCode() == javafx.scene.input.KeyCode.ENTER) { rowAction(node.id(), table); event.consume(); } });
        var filter = new TextField(); filter.setPromptText("Filter"); filter.setAccessibleText("Filter");
        filter.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= 256 ? change : null));
        filter.textProperty().addListener((obs, old, value) -> {
            String term = value.toLowerCase(Locale.ROOT);
            filtered.setPredicate(row -> row.cells().values().stream().anyMatch(text -> text.toLowerCase(Locale.ROOT).contains(term)));
        });
        return new VBox(4, filter, table);
    }
    private void rowAction(String id, TableView<UiNode.Row> table) {
        var row = table.getSelectionModel().getSelectedItem();
        if (!closed && row != null) emit(id, Map.of("row", row.id()));
    }
    VBox tool(UiView view) {
        var body = render(view.root());
        var heading = new Label(view.title());
        heading.getStyleClass().add("rme-plugin-tool-title");
        var content = new VBox(8, heading, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        content.setPadding(new Insets(8));
        return content;
    }

    record ViewState(String focus, int anchor, int caret, Map<String, Double> scroll) {
        static ViewState capture(Node root) {
            var owner = root.getScene() == null ? null : root.getScene().getFocusOwner();
            String focus = null;
            int anchor = 0, caret = 0;
            for (var node = owner; node != null; node = node.getParent()) {
                if (node != root) continue;
                if (owner.getId() != null && owner.getId().startsWith("plugin-ui-")) focus = owner.getId();
                if (owner instanceof TextInputControl input) {
                    anchor = input.getAnchor();
                    caret = input.getCaretPosition();
                }
                break;
            }
            var scroll = new HashMap<String, Double>();
            root.lookupAll(".scroll-pane").forEach(node -> {
                if (node instanceof ScrollPane pane && pane.getId() != null) scroll.put(pane.getId(), pane.getVvalue());
            });
            return new ViewState(focus, anchor, caret, scroll);
        }

        void restore(Node root) {
            scroll.forEach((id, position) -> {
                if (root.lookup("#" + id) instanceof ScrollPane pane) pane.setVvalue(position);
            });
            if (focus == null) return;
            var target = root.lookup("#" + focus);
            if (target == null || target.isDisabled()) return;
            target.requestFocus();
            if (target instanceof TextInputControl input) input.selectRange(anchor, caret);
        }
    }
    @Override public void close() { closed = true; pending = null; throttle.stop(); throttle.setOnFinished(null); inputs.clear(); validators.clear(); validityChanged = () -> { }; }
}
