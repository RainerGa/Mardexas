/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.ui.AccessibilityOptions;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.ui.dialogs.DialogButtons;
import java.util.TreeSet;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** One fixed plugin identity per dialog, independent of subsequent list refreshes. */
final class PluginConfigurationDialog extends Dialog<Void> {
    private final PluginManifest manifest;
    private final boolean active;
    private final VBox content = new VBox(10);

    PluginConfigurationDialog(Window owner, String id, PluginManifest manifest, boolean active) {
        this.manifest = manifest;
        this.active = active;
        if (owner != null) initOwner(owner);
        AccessibilityOptions.applyDialogFont(this);
        setTitle(I18n.text("plugins.configuration"));
        setHeaderText(id);
        getDialogPane().getButtonTypes().add(DialogButtons.CLOSE);
        content.setPrefWidth(450);
        if (manifest != null) {
            label(manifest.version() + " · " + manifest.publisher() + " · "
                    + I18n.text(active ? "plugins.active" : "plugins.inactive"));
            if (!manifest.permissions().isEmpty()) label(String.join(", ", new TreeSet<>(manifest.permissions())));
        }
        getDialogPane().setContent(content);
        setResizable(true);
        setOnShown(event -> {
            var first = content.getChildren().stream().filter(Button.class::isInstance)
                    .filter(node -> !node.isDisabled()).findFirst();
            first.ifPresent(node -> node.requestFocus());
        });
    }

    Window ownerWindow() { return getDialogPane().getScene().getWindow(); }

    void label(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        content.getChildren().add(label);
    }

    Button action(String key, Runnable action) {
        var button = new Button(I18n.text(key));
        button.setId(key);
        button.setOnAction(event -> action.run());
        content.getChildren().add(button);
        return button;
    }

    void permissions(java.util.Set<String> optional, java.util.Set<String> granted,
                     java.util.function.Consumer<java.util.Set<String>> apply) {
        label(I18n.text("plugins.permissions.title"));
        var selected = new TreeSet<>(optional);
        selected.retainAll(granted);
        var original = java.util.Set.copyOf(selected);
        var button = new Button(I18n.text("plugins.permissions.apply"));
        button.setId("plugins.permissions.apply");
        button.setDisable(true);
        for (var permission : new TreeSet<>(optional)) {
            var choice = new javafx.scene.control.CheckBox(permission);
            choice.setSelected(selected.contains(permission));
            choice.setOnAction(_ -> {
                if (choice.isSelected()) selected.add(permission);
                else selected.remove(permission);
                button.setDisable(selected.equals(original));
            });
            content.getChildren().add(choice);
        }
        button.setOnAction(_ -> apply.accept(java.util.Set.copyOf(selected)));
        content.getChildren().add(button);
    }

    private boolean supportsFolders() {
        return manifest.permissions().contains("workspace.files.read")
                || manifest.permissions().contains("workspace.files.write");
    }

    void editorOptions(boolean settings, Runnable edit, Runnable grant, Runnable revoke) {
        if (manifest == null || !active) return;
        if (settings) action("plugins.settings", edit);
        if (supportsFolders()) {
            action("plugins.workspaceRoot", grant);
            action("plugins.workspaceRevoke", revoke);
        }
    }

    void describeOptions() {
        if (!active && (supportsFolders() || manifest.permissions().contains("settings"))) {
            label(I18n.text("plugins.activateForSettings"));
        } else if (content.getChildren().stream().noneMatch(Button.class::isInstance)) {
            label(I18n.text("plugins.noSettings"));
        }
    }

    void network(String title, Runnable configure, boolean configured, Runnable clear) {
        var button = action("plugins.http.configure", configure);
        if (title != null) button.setText(title + "…");
        action("plugins.http.clear", () -> {
            if (confirm(ownerWindow(), getHeaderText(), "plugins.http.clear", "plugins.http.clearConfirm")) clear.run();
        }).setDisable(!configured);
    }

    static boolean confirm(Window owner, String target, String actionKey, String messageKey) {
        var proceed = new ButtonType(I18n.text(actionKey));
        var alert = new Alert(Alert.AlertType.CONFIRMATION, I18n.text(messageKey), DialogButtons.CANCEL, proceed);
        if (owner != null) alert.initOwner(owner);
        AccessibilityOptions.applyDialogFont(alert);
        alert.setTitle(proceed.getText());
        alert.setHeaderText(target);
        var cancel = (Button) alert.getDialogPane().lookupButton(DialogButtons.CANCEL);
        cancel.setDefaultButton(true);
        alert.setOnShown(event -> cancel.requestFocus());
        return alert.showAndWait().orElse(DialogButtons.CANCEL) == proceed && (owner == null || owner.isShowing());
    }
}
