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
import javafx.scene.text.Text;
import javafx.scene.text.TextFlow;
import de.richmarkdown.markdown.*;

/** Converts bounded SDK data into native accessible controls. No plugin classes, markup or styles are evaluated. */
final class PluginUiRenderer implements AutoCloseable {
    private final Map<String,Supplier<String>> inputs = new LinkedHashMap<>();
    private final List<BooleanSupplier> validators = new ArrayList<>();
    private final PauseTransition throttle = new PauseTransition(Duration.millis(150));
    private final BiConsumer<String,Map<String,String>> events;
    private String pending;
    private Runnable networkConfiguration = () -> { };
    private final Map<String, Button> buttons = new HashMap<>();
    private final Map<String, TextArea> composers = new HashMap<>();
    private String cancelAction = "";
    private TextArea requestedFocus;

    void onNetworkConfiguration(Runnable action) { networkConfiguration = action; }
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
                for (int i = 0; i < node.children().size(); i++) {
                    var child = node.children().get(i);
                    var control = column.getChildren().get(i);
                    if (child.kind() == UiNode.Kind.SCROLL && child.options().contains("limit")) {
                        var scroll = (ScrollPane) control;
                        scroll.maxHeightProperty().bind(column.heightProperty().multiply(child.min() / 100.0));
                        VBox.setVgrow(scroll, Priority.NEVER);
                    }
                    if (child.kind() == UiNode.Kind.COMPOSER && child.options().contains("fill")) {
                        var area = (TextArea) control;
                        area.setMinHeight(Region.USE_COMPUTED_SIZE);
                        area.setMaxHeight(Double.MAX_VALUE);
                        VBox.setVgrow(area, Priority.ALWAYS);
                    }
                }
                yield column;
            }
            case VERTICAL_SPLIT -> {
                var split = new VBox();
                split.setMinHeight(0);
                for (int i = 0; i < 2; i++) {
                    var region = new VBox(render(node.children().get(i)));
                    VBox.setVgrow(region.getChildren().getFirst(), Priority.ALWAYS);
                    region.setMinHeight(0);
                    double fraction = (i == 0 ? 100 - node.min() : node.min()) / 100.0;
                    region.prefHeightProperty().bind(split.heightProperty().multiply(fraction));
                    region.setMaxHeight(Region.USE_PREF_SIZE);
                    split.getChildren().add(region);
                }
                yield split;
            }
            case FLOW -> {
                var flow = new FlowPane(6, 6, node.children().stream().map(this::render).toArray(Node[]::new));
                for (var child : flow.getChildren()) {
                    if (child instanceof Labeled label) label.maxWidthProperty().bind(flow.widthProperty());
                }
                yield flow;
            }
            case CARD_GRID -> cardGrid(node);
            case HEADING -> {
                var title = wrappedMessage(node.label());
                title.getStyleClass().add("plugin-section-title");
                var description = wrappedMessage(node.value());
                description.getStyleClass().add("plugin-section-description");
                var heading = new VBox(4, title, description);
                heading.getStyleClass().add("plugin-section-heading");
                yield heading;
            }
            case DETAILS -> {
                var details = new TitledPane(node.label(), node.children().isEmpty() ? null : render(node.children().getFirst()));
                details.setExpanded(Boolean.parseBoolean(node.value()));
                if (details.getContent() instanceof ScrollPane scroll) scroll.setPrefViewportHeight(150);
                yield details;
            }
            case CHAT_MESSAGE -> {
                var author = new Label(node.label());
                author.getStyleClass().add("plugin-message-author");
                Node message;
                if (node.options().contains("markdown")) {
                    var rendered = new VBox(4);
                    try {
                        for (var block : new MarkdownParser().parse(node.value()).getBlocks())
                            rendered.getChildren().add(messageBlock(block));
                        message = rendered;
                    } catch (RuntimeException invalid) {
                        message = wrappedMessage(node.value());
                    }
                } else message = wrappedMessage(node.value());
                var copy = new MenuItem(de.richmarkdown.i18n.I18n.text("menu.copy"));
                copy.setOnAction(event -> {
                    var content = new javafx.scene.input.ClipboardContent();
                    content.putString(node.value());
                    javafx.scene.input.Clipboard.getSystemClipboard().setContent(content);
                });
                var card = new VBox(4, author, message);
                var menu = new ContextMenu(copy);
                card.setOnContextMenuRequested(event -> menu.show(card, event.getScreenX(), event.getScreenY()));
                card.getStyleClass().add("plugin-chat-message");
                for (String style : List.of("outgoing", "before", "after")) {
                    if (node.options().contains(style)) card.getStyleClass().add("plugin-message-" + style);
                }
                yield card;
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
            case TEXT_FIELD, TEXT_AREA, COMPOSER -> {
                TextInputControl input = node.kind() == UiNode.Kind.TEXT_FIELD ? new TextField(node.value()) : new TextArea(node.value());
                input.setPromptText(node.label());
                input.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= 16384 ? change : null));
                inputs.put(node.id(), input::getText); validators.add(() -> !node.required() || !input.getText().isBlank());
                input.textProperty().addListener((obs, old, value) -> changed(node.id()));
                if (node.kind() == UiNode.Kind.TEXT_AREA && input instanceof TextArea area) {
                    area.setWrapText(true);
                    area.setPrefRowCount(5);
                }
                if (node.kind() == UiNode.Kind.COMPOSER && input instanceof TextArea area) {
                    if (!node.options().isEmpty()) composers.put(node.options().getFirst(), area);
                    if (node.options().size() > 1) cancelAction = node.options().get(1);
                    if (node.options().size() > 2 && "focus".equals(node.options().get(2))) requestedFocus = area;
                    area.setWrapText(true);
                    area.setPrefRowCount(2);
                    if (!node.options().contains("fill")) {
                        area.setMinHeight(Region.USE_PREF_SIZE);
                        area.setMaxHeight(Region.USE_PREF_SIZE);
                        Runnable resize = () -> {
                            int columns = Math.max(12, (int) (area.getWidth() / Math.max(1, area.getFont().getSize() * .6)));
                            int rows = area.getText().lines().mapToInt(line -> Math.max(1, (line.length() + columns - 1) / columns)).sum();
                            area.setPrefRowCount(Math.max(2, Math.min(6, rows)));
                        };
                        area.widthProperty().addListener((_, _, _) -> resize.run());
                        area.textProperty().addListener((_, _, _) -> resize.run());
                    }
                    area.setOnKeyPressed(event -> {
                        if (event.getCode() == javafx.scene.input.KeyCode.ENTER && !event.isShiftDown()) {
                            var button = buttons.get(node.options().isEmpty() ? "" : node.options().getFirst());
                            if (button != null && !button.isDisabled() && !area.getText().isBlank()) button.fire();
                            event.consume();
                        }
                    });
                }
                yield input;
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
            case BUTTON, PRIMARY_BUTTON, NETWORK_BUTTON, ACTION_CARD, ICON_BUTTON -> {
                var button = new Button(node.label());
                button.setWrapText(true);
                buttons.put(node.id(), button);
                if (node.kind() == UiNode.Kind.ACTION_CARD) styleActionCard(button, node);
                if (node.kind() == UiNode.Kind.ICON_BUTTON && de.richmarkdown.ui.CommandIcons.supports(node.options().getFirst()))
                    button.setGraphic(de.richmarkdown.ui.CommandIcons.create(node.options().getFirst(), 18));
                if (node.kind() == UiNode.Kind.PRIMARY_BUTTON
                        || node.kind() == UiNode.Kind.NETWORK_BUTTON && node.options().contains("primary"))
                    button.getStyleClass().add("plugin-primary-action");
                button.setOnAction(action -> {
                    if (!closed && valid()) {
                        pending = null;
                        throttle.stop();
                        if (node.kind() == UiNode.Kind.NETWORK_BUTTON) {
                            networkConfiguration.run();
                            emit(node.id(), values());
                        } else {
                            if (node.kind() == UiNode.Kind.ACTION_CARD && node.options().size() > 1) {
                                var composer = composers.get(node.options().get(1));
                                if (composer != null && !composer.isDisabled()) {
                                    composer.requestFocus();
                                    composer.positionCaret(composer.getLength());
                                }
                            }
                            emit(node.id(), values());
                        }
                    }
                });
                yield button;
            }
            case LIST_VIEW -> {
                var list = new ListView<String>(javafx.collections.FXCollections.observableArrayList(node.options())); list.setPrefHeight(180);
                list.getSelectionModel().selectedItemProperty().addListener((obs, old, value) -> {
                    if (value != null && !closed) emit(node.id(), Map.of("selected", value));
                }); yield list;
            }
            case TABLE_VIEW -> table(node);
        };
        result.setId("plugin-ui-" + node.id());
        result.setAccessibleText(node.kind() == UiNode.Kind.ACTION_CARD
                ? node.label() + ". " + node.value() : node.label());
        result.getStyleClass().add("rme-plugin-ui"); result.setDisable(!node.enabled()); result.setVisible(node.visible());
        result.managedProperty().bind(result.visibleProperty());
        if (result instanceof Region region) {
            region.setMaxWidth(Double.MAX_VALUE);
            if (region instanceof VBox || region instanceof FlowPane || region instanceof TextInputControl
                    || region instanceof ComboBox<?> || region instanceof Labeled) region.setMinWidth(0);
        }
        if (result instanceof ScrollPane scroll && node.kind() == UiNode.Kind.SCROLL) {
            scroll.getStyleClass().add("rme-plugin-scroll");
            scroll.setMinHeight(0);
            if (node.options().contains("fill")) scroll.setFitToHeight(true);
            scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
            if ("end".equals(node.value())) scroll.setVvalue(1);
        }
        return result;
    }
    private GridPane cardGrid(UiNode node) {
        var grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setMinWidth(0);
        grid.setPrefWidth(260);
        var cards = node.children().stream().map(this::render).toList();
        grid.getChildren().setAll(cards);
        java.util.function.IntConsumer arrange = columns -> {
            grid.getColumnConstraints().clear();
            for (int i = 0; i < columns; i++) {
                var constraint = new ColumnConstraints();
                constraint.setPercentWidth(100.0 / columns);
                constraint.setHgrow(Priority.ALWAYS);
                grid.getColumnConstraints().add(constraint);
            }
            for (int i = 0; i < cards.size(); i++) {
                GridPane.setColumnIndex(cards.get(i), i % columns);
                GridPane.setRowIndex(cards.get(i), i / columns);
                GridPane.setVgrow(cards.get(i), Priority.ALWAYS);
            }
        };
        arrange.accept(1);
        grid.widthProperty().addListener((_, _, width) -> {
            int columns = Math.max(1, Math.min(Math.min(3, cards.size()), (int) ((width.doubleValue() + 10) / 235)));
            if (columns != grid.getColumnConstraints().size()) arrange.accept(columns);
        });
        return grid;
    }

    private static void styleActionCard(Button button, UiNode node) {
        var title = wrappedMessage(node.label());
        title.getStyleClass().add("plugin-card-title");
        var description = wrappedMessage(node.value());
        description.getStyleClass().add("plugin-card-description");
        var heading = new HBox(8);
        heading.setAlignment(javafx.geometry.Pos.CENTER_LEFT);
        if (!node.options().isEmpty() && de.richmarkdown.ui.CommandIcons.supports(node.options().getFirst())) {
            heading.getChildren().add(de.richmarkdown.ui.CommandIcons.create(node.options().getFirst(), 19));
        }
        heading.getChildren().add(title);
        HBox.setHgrow(title, Priority.ALWAYS);
        var content = new VBox(6, heading, description);
        content.setMinWidth(0);
        button.setContentDisplay(ContentDisplay.GRAPHIC_ONLY);
        button.setGraphic(content);
        button.setAlignment(javafx.geometry.Pos.TOP_LEFT);
        button.setMinWidth(0);
        button.setMaxHeight(Double.MAX_VALUE);
        content.prefWidthProperty().bind(javafx.beans.binding.Bindings.when(button.widthProperty().greaterThan(28))
                .then(button.widthProperty().subtract(28)).otherwise(210));
        button.getStyleClass().add("plugin-action-card");
    }

    private static Label wrappedMessage(String value) {
        var label = new Label(value);
        label.setWrapText(true);
        label.setMinWidth(0);
        return label;
    }

    /** Renders the parser's data model using text nodes only; no external resources are opened. */
    private static Node messageBlock(Block block) {
        return switch (block) {
            case ParagraphBlock paragraph -> messageRuns(paragraph.getInlines());
            case HeadingBlock heading -> {
                var text = messageRuns(heading.getInlines());
                text.getStyleClass().add("plugin-message-heading");
                yield text;
            }
            case ListItemBlock item -> {
                var runs = messageRuns(item.getInlines());
                runs.getChildren().addFirst(new Text(item.isNumbered() ? item.getStartNumber() + ". " : "• "));
                runs.setPadding(new Insets(0, 0, 0, Math.min(5, item.getLevel()) * 10));
                yield runs;
            }
            case QuoteBlock quote -> {
                var box = new VBox(3, quote.getChildren().stream().map(PluginUiRenderer::messageBlock).toArray(Node[]::new));
                box.getStyleClass().add("plugin-message-quote");
                yield box;
            }
            case CodeBlockBlock code -> {
                var label = wrappedMessage(String.join("\n", code.getLines()));
                label.getStyleClass().add("plugin-message-code");
                yield label;
            }
            case HorizontalRuleBlock _ -> new Separator();
            default -> wrappedMessage(new MarkdownWriter().write(MarkdownModel.of(List.of(block))));
        };
    }

    private static TextFlow messageRuns(List<Inline> inlines) {
        var flow = new TextFlow();
        flow.setMinWidth(0);
        for (var inline : inlines) {
            var text = new Text(inline.getText());
            text.getStyleClass().add("plugin-message-text");
            if (inline.isBold()) text.getStyleClass().add("plugin-message-bold");
            if (inline.isItalic()) text.getStyleClass().add("plugin-message-italic");
            if (inline.isCode()) text.getStyleClass().add("plugin-message-code");
            text.setUnderline(inline.isUnderline());
            text.setStrikethrough(inline.isStrikethrough());
            flow.getChildren().add(text);
        }
        return flow;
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
        composers.forEach((id, area) -> {
            var button = buttons.get(id);
            if (button != null && !button.isDisabled()) {
                button.disableProperty().bind(javafx.beans.binding.Bindings.createBooleanBinding(
                        () -> area.getText().isBlank(), area.textProperty()));
            }
        });
        var heading = new Label(view.title());
        heading.getStyleClass().add("rme-plugin-tool-title");
        var content = view.title().equals(view.root().label()) ? new VBox(8, body) : new VBox(8, heading, body);
        VBox.setVgrow(body, Priority.ALWAYS);
        content.setPadding(new Insets(8));
        if (view.root().kind() == UiNode.Kind.VERTICAL_SPLIT) content.setMinHeight(0);
        content.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, event -> {
            if (event.getCode() != javafx.scene.input.KeyCode.ESCAPE) return;
            var button = buttons.get(cancelAction);
            if (button != null && !button.isDisabled()) {
                button.fire();
                event.consume();
            }
        });
        return content;
    }

    boolean requestsFocus() { return requestedFocus != null; }

    de.richmarkdown.plugins.UiEvent pendingEvent(de.richmarkdown.plugins.UiView view) {
        return pending == null || !valid() ? null : new de.richmarkdown.plugins.UiEvent(
                view.documentId(), view.id(), pending, "action", values());
    }

    void clearPending() {
        throttle.stop();
        pending = null;
    }

    void focusComposer() {
        if (requestedFocus != null && requestedFocus.getScene() != null && !requestedFocus.isDisabled()) {
            requestedFocus.requestFocus();
            requestedFocus.positionCaret(requestedFocus.getLength());
        }
    }

    record ViewState(String focus, int anchor, int caret, boolean atEnd, Map<String, Double> scroll, Map<String, Boolean> expanded) {
        static ViewState capture(Node root) {
            var owner = root.getScene() == null ? null : root.getScene().getFocusOwner();
            String focus = null;
            int anchor = 0, caret = 0;
            boolean atEnd = false;
            for (var node = owner; node != null; node = node.getParent()) {
                if (node != root) continue;
                if (owner.getId() != null && owner.getId().startsWith("plugin-ui-")) focus = owner.getId();
                if (owner instanceof TextInputControl input) {
                    anchor = input.getAnchor();
                    caret = input.getCaretPosition();
                    atEnd = anchor == caret && caret == input.getLength();
                }
                break;
            }
            var scroll = new HashMap<String, Double>();
            root.lookupAll(".scroll-pane").forEach(node -> {
                if (node instanceof ScrollPane pane && pane.getId() != null && pane.getContent() != null
                        && pane.getContent().getLayoutBounds().getHeight() > pane.getViewportBounds().getHeight()) {
                    scroll.put(pane.getId(), pane.getVvalue());
                }
            });
            var expanded = new HashMap<String, Boolean>();
            root.lookupAll(".titled-pane").forEach(node -> {
                if (node instanceof TitledPane pane && pane.getId() != null) expanded.put(pane.getId(), pane.isExpanded());
            });
            return new ViewState(focus, anchor, caret, atEnd, scroll, expanded);
        }

        void restore(Node root) {
            expanded.forEach((id, open) -> {
                if (root.lookup("#" + id) instanceof TitledPane pane) pane.setExpanded(open);
            });
            scroll.forEach((id, position) -> {
                if (root.lookup("#" + id) instanceof ScrollPane pane) pane.setVvalue(position);
            });
            if (focus == null) return;
            var target = root.lookup("#" + focus);
            if (target == null || target.isDisabled()) return;
            target.requestFocus();
            if (target instanceof TextInputControl input) {
                if (atEnd) input.positionCaret(input.getLength());
                else input.selectRange(anchor, caret);
            }
        }
    }
    @Override public void close() { closed = true; pending = null; throttle.stop(); throttle.setOnFinished(null); inputs.clear(); buttons.clear(); composers.clear(); validators.clear(); validityChanged = () -> { }; }
}
