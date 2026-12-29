/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.i18n.I18n;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import javafx.beans.InvalidationListener;
import javafx.beans.value.ChangeListener;
import javafx.scene.Cursor;
import javafx.scene.Node;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.MouseButton;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** Host-owned right dock, shared by native tools and legacy plugin panels. */
final class EditorPluginSidebar implements AutoCloseable {
    static final String WIDTH_PREFERENCE = "plugins.sidebar.width";
    private static final double DEFAULT_WIDTH = 360;
    private static final double MIN_WIDTH = 220;
    private static final double DIVIDER_WIDTH = 8;
    private static final double MIN_EDITOR_WIDTH = 280;
    // All editor windows share the application profile. Access is confined to the FX thread.
    private static final Set<EditorPluginSidebar> OPEN_SIDEBARS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private record Group(Tab tab, VBox content) { }

    private final BorderPane root;
    private final boolean workspace;
    private Runnable changed = () -> {};
    private Map<String, String> available = Map.of();
    private final VBox panel;
    private final TabPane tabs = new TabPane();
    private final Map<String, Group> groups = new LinkedHashMap<>();
    private final Region divider = new Region();
    private final HBox dock;
    private final Node previousRight;
    private final Node mountedRight;
    private final InvalidationListener layoutChanged = observable -> resize();
    private final ChangeListener<Node> leftChanged = (observable, old, current) -> {
        observeLeft(old, false);
        observeLeft(current, true);
        resize();
    };
    private final Tooltip resizeTooltip = new Tooltip(I18n.text("plugins.sidebar.resize"));
    private double preferredWidth = readWidth();
    private double dragX;
    private double dragWidth;
    private boolean dragging;

    EditorPluginSidebar(BorderPane root, VBox panel) {
        this(root, panel, false);
    }

    EditorPluginSidebar(BorderPane root, VBox panel, boolean workspace) {
        this.workspace = workspace;
        this.root = root;
        this.panel = panel;
        if (workspace) panel.getStyleClass().add("rme-workspace-sidebar");
        tabs.setId("plugin-sidebar-tabs");
        tabs.setTabClosingPolicy(TabPane.TabClosingPolicy.UNAVAILABLE);
        VBox.setVgrow(tabs, Priority.ALWAYS);

        divider.setId("plugin-sidebar-divider");
        divider.getStyleClass().add("rme-plugin-divider");
        // The workspace panel's stylesheet does not cascade to its sibling.
        if (workspace) {
            divider.getStylesheets().setAll(panel.getStylesheets());
        }
        divider.setMinWidth(DIVIDER_WIDTH);
        divider.setPrefWidth(DIVIDER_WIDTH);
        divider.setMaxWidth(DIVIDER_WIDTH);
        divider.setCursor(Cursor.H_RESIZE);
        divider.setFocusTraversable(true);
        divider.setAccessibleText(resizeTooltip.getText());
        Tooltip.install(divider, resizeTooltip);
        divider.setOnMousePressed(event -> {
            if (event.getButton() != MouseButton.PRIMARY) return;
            dragging = true;
            dragX = event.getScreenX();
            dragWidth = panel.getWidth();
            divider.requestFocus();
            event.consume();
        });
        divider.setOnMouseDragged(event -> {
            if (!dragging) return;
            setWidth(dragWidth + dragX - event.getScreenX());
            event.consume();
        });
        divider.setOnMouseReleased(event -> {
            if (!dragging) return;
            dragging = false;
            saveWidth();
            event.consume();
        });
        divider.setOnKeyPressed(event -> {
            switch (event.getCode()) {
                case LEFT -> setWidth(panel.getWidth() + 32);
                case RIGHT -> setWidth(panel.getWidth() - 32);
                default -> { return; }
            }
            saveWidth();
            event.consume();
        });

        dock = new HBox(divider, panel);
        dock.visibleProperty().bind(panel.visibleProperty());
        dock.managedProperty().bind(panel.visibleProperty());
        previousRight = workspace ? null : root.getRight();
        if (previousRight == null) {
            mountedRight = dock;
        } else {
            root.setRight(null);
            var column = new VBox(previousRight, dock);
            VBox.setVgrow(dock, Priority.ALWAYS);
            mountedRight = column;
        }
        if (!workspace) root.setRight(mountedRight);
        root.widthProperty().addListener(layoutChanged);
        root.leftProperty().addListener(leftChanged);
        observeLeft(root.getLeft(), true);
        resize();
        OPEN_SIDEBARS.add(this);
    }

    void available(Map<String, String> titles) {
        if (available.equals(titles)) return;
        available = Map.copyOf(titles);
        titles.forEach(this::content);
        refresh();
    }

    boolean mounted() { return root.getRight() == mountedRight; }

    void mount(boolean active) {
        resize();
        if (active && root.getRight() != mountedRight) root.setRight(mountedRight);
        else if (!active && root.getRight() == mountedRight) root.setRight(previousRight);
    }

    void onChange(Runnable change) {
        changed = change;
        tabs.getSelectionModel().selectedItemProperty().addListener((_, _, _) -> changed.run());
    }

    String selection() {
        var selected = tabs.getSelectionModel().getSelectedItem();
        return groups.entrySet().stream().filter(entry -> entry.getValue().tab() == selected)
                .map(Map.Entry::getKey).findFirst().orElse(null);
    }

    void select(String id) {
        var group = groups.get(id);
        if (group != null) tabs.getSelectionModel().select(group.tab());
    }

    Map<String, String> titles() {
        var titles = new LinkedHashMap<String, String>();
        groups.forEach((id, group) -> {
            if (!group.content().getChildren().isEmpty()) titles.put(id, group.tab().getText());
        });
        return titles;
    }

    VBox content(String pluginId, String title) {
        var group = groups.get(pluginId);
        if (group == null) {
            var content = new VBox(8);
            var scroll = new ScrollPane(content);
            scroll.setFitToWidth(true);
            scroll.setFitToHeight(true);
            scroll.getStyleClass().add("rme-plugin-scroll");
            var tab = new Tab(title.isBlank() ? pluginId : title, scroll);
            if (workspace) {
                var hint = new javafx.scene.control.Label(I18n.text("plugins.panel.open"));
                hint.setWrapText(true);
                hint.setPadding(new javafx.geometry.Insets(12));
                hint.visibleProperty().bind(javafx.beans.binding.Bindings.isEmpty(content.getChildren()));
                tab.setContent(new javafx.scene.layout.StackPane(scroll, hint));
            }
            tab.setTooltip(new Tooltip(pluginId));
            group = new Group(tab, content);
            groups.put(pluginId, group);
            tabs.getTabs().add(tab);
        } else if (group.tab().getText().equals(pluginId) && !title.isBlank()) {
            group.tab().setText(title);
        }
        return group.content();
    }

    void refresh() {
        groups.entrySet().removeIf(entry -> {
            var group = entry.getValue();
            if (!group.content().getChildren().isEmpty() || available.containsKey(entry.getKey())) return false;
            tabs.getTabs().remove(group.tab());
            return true;
        });
        if (groups.isEmpty()) {
            panel.getChildren().remove(tabs);
        if (workspace) panel.getStyleClass().remove("rme-workspace-sidebar");
        } else if (!panel.getChildren().contains(tabs)) {
            panel.getChildren().add(tabs);
        }
    }

    private static double readWidth() {
        try {
            double width = Double.parseDouble(I18n.preference(WIDTH_PREFERENCE, Double.toString(DEFAULT_WIDTH)));
            return Double.isFinite(width) && width >= MIN_WIDTH ? width : DEFAULT_WIDTH;
        } catch (NumberFormatException invalid) {
            return DEFAULT_WIDTH;
        }
    }

    private void observeLeft(Node left, boolean add) {
        if (left == null) return;
        if (add) {
            left.layoutBoundsProperty().addListener(layoutChanged);
            left.managedProperty().addListener(layoutChanged);
        } else {
            left.layoutBoundsProperty().removeListener(layoutChanged);
            left.managedProperty().removeListener(layoutChanged);
        }
    }

    private double availableWidth() {
        if (root.getWidth() <= 0) return preferredWidth;
        var left = root.getLeft();
        double leftWidth = left != null && left.isManaged()
                ? Math.max(left.getLayoutBounds().getWidth(), left.prefWidth(-1)) : 0;
        double minimum = workspace && root.getCenter() instanceof javafx.scene.control.SplitPane
                ? 2 * MIN_EDITOR_WIDTH : MIN_EDITOR_WIDTH;
        return Math.max(0, root.getWidth() - leftWidth - minimum - DIVIDER_WIDTH
                - root.getInsets().getLeft() - root.getInsets().getRight());
    }

    private void resize() {
        double width = Math.min(preferredWidth, availableWidth());
        panel.setMinWidth(width);
        panel.setPrefWidth(width);
        panel.setMaxWidth(width);
    }

    private void setWidth(double width) {
        double available = availableWidth();
        if (available < MIN_WIDTH) return;
        preferredWidth = Math.max(MIN_WIDTH, Math.min(available, width));
        resize();
    }

    private void saveWidth() {
        I18n.setPreference(WIDTH_PREFERENCE, Double.toString(preferredWidth));
        for (var sidebar : OPEN_SIDEBARS) {
            if (sidebar == this || sidebar.dragging) continue;
            sidebar.preferredWidth = preferredWidth;
            sidebar.resize();
        }
    }

    @Override public void close() {
        changed = () -> {};
        if (dragging) saveWidth();
        OPEN_SIDEBARS.remove(this);
        root.widthProperty().removeListener(layoutChanged);
        root.leftProperty().removeListener(leftChanged);
        observeLeft(root.getLeft(), false);
        Tooltip.uninstall(divider, resizeTooltip);
        dock.visibleProperty().unbind();
        dock.managedProperty().unbind();
        dock.getChildren().clear();
        if (mountedRight instanceof VBox column) column.getChildren().clear();
        if (root.getRight() == mountedRight) root.setRight(previousRight);
        tabs.getTabs().clear();
        groups.clear();
        panel.getChildren().remove(tabs);
        if (workspace) panel.getStyleClass().remove("rme-workspace-sidebar");
    }
}
