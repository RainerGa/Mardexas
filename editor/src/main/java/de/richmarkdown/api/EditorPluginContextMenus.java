/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.stage.Window;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Adds disposable commands to public JavaFX popup menus without depending on editor skin internals. */
final class EditorPluginContextMenus implements AutoCloseable {
    private final Node owner;
    private final ContextMenu source;
    private final String title;
    private final Map<ContextMenu, Contribution> attached = new HashMap<>();
    private final ListChangeListener<Window> windows = change -> {
        while (change.next()) {
            for (Window removed : change.getRemoved()) if (removed instanceof ContextMenu popup) detach(popup);
            for (Window added : change.getAddedSubList()) if (added instanceof ContextMenu popup) attach(popup);
        }
    };
    private final ListChangeListener<MenuItem> commands = change -> refresh();

    EditorPluginContextMenus(Node owner, ContextMenu source, String title) {
        this.owner = owner;
        this.source = source;
        this.title = title;
        Window.getWindows().addListener(windows);
        source.getItems().addListener(commands);
        refresh();
    }

    private boolean owns(ContextMenu popup) {
        if (popup == source) return false;
        for (Node node = popup.getOwnerNode(); node != null; node = node.getParent()) if (node == owner) return true;
        return false;
    }

    private void attach(ContextMenu popup) {
        if (!owns(popup) || source.getItems().isEmpty() || attached.containsKey(popup)) return;
        var menu = new Menu(title);
        for (MenuItem command : source.getItems()) {
            var item = new MenuItem(command.getText());
            item.disableProperty().bind(command.disableProperty());
            item.visibleProperty().bind(command.visibleProperty());
            item.setOnAction(event -> { if (!command.isDisable()) command.fire(); });
            menu.getItems().add(item);
        }
        SeparatorMenuItem separator = popup.getItems().isEmpty() ? null : new SeparatorMenuItem();
        if (separator != null) popup.getItems().add(separator);
        popup.getItems().add(menu);
        attached.put(popup, new Contribution(menu, separator));
    }

    private void detach(ContextMenu popup) {
        Contribution contribution = attached.remove(popup);
        if (contribution == null) return;
        popup.getItems().remove(contribution.menu());
        if (contribution.separator() != null) popup.getItems().remove(contribution.separator());
        for (MenuItem item : contribution.menu().getItems()) {
            item.disableProperty().unbind(); item.visibleProperty().unbind(); item.setOnAction(null);
        }
        contribution.menu().getItems().clear();
    }

    private void refresh() {
        for (ContextMenu popup : List.copyOf(attached.keySet())) detach(popup);
        for (Window window : List.copyOf(Window.getWindows())) if (window instanceof ContextMenu popup) attach(popup);
    }

    @Override public void close() {
        Window.getWindows().removeListener(windows);
        source.getItems().removeListener(commands);
        for (ContextMenu popup : List.copyOf(attached.keySet())) detach(popup);
    }

    private record Contribution(Menu menu, SeparatorMenuItem separator) { }
}
