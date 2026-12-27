/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.plugins.PluginManifest;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.stage.Stage;
import javafx.stage.Window;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginConfigurationDialogTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    private static PluginConfigurationDialog dialog(String id, Set<String> permissions, boolean active) {
        return new PluginConfigurationDialog(null, id,
                new PluginManifest(id, "1", 2, "Example", "example.Plugin", permissions), active);
    }

    private static List<Button> actions(PluginConfigurationDialog dialog) {
        return ((VBox) dialog.getDialogPane().getContent()).getChildren().stream()
                .filter(Button.class::isInstance).map(Button.class::cast).toList();
    }

    @Test void changingOptionalPermissionsPreservesOtherSelections() {
        FxTestUtil.runAndWait(() -> {
            var dialog = dialog("example", Set.of("commands", "ui.dialogs"), true);
            var result = new java.util.concurrent.atomic.AtomicReference<Set<String>>();
            dialog.permissions(Set.of("settings", "ui.dialogs"), Set.of("commands", "ui.dialogs"), result::set);
            var apply = actions(dialog).getFirst();
            assertTrue(apply.isDisabled());
            var content = (javafx.scene.layout.VBox) dialog.getDialogPane().getContent();
            var settings = content.getChildren().stream().filter(javafx.scene.control.CheckBox.class::isInstance)
                    .map(javafx.scene.control.CheckBox.class::cast).filter(choice -> "settings".equals(choice.getText()))
                    .findFirst().orElseThrow();
            settings.fire();
            assertFalse(apply.isDisabled());
            apply.fire();
            assertEquals(Set.of("settings", "ui.dialogs"), result.get());
            settings.fire();
            assertTrue(apply.isDisabled());
        });
    }

    @Test void activeFolderAndSettingsActionsAreSeparateFromNetworkProfiles() {
        FxTestUtil.runAndWait(() -> {
            var calls = new ArrayList<String>();
            var folders = dialog("example.files", Set.of("workspace.files.read", "settings"), true);
            var network = dialog("example.network", Set.of("net.http.async", "settings"), true);
            try {
                folders.editorOptions(true, () -> calls.add("settings"), () -> calls.add("grant"), () -> calls.add("revoke"));
                folders.show();
                assertEquals("example.files", folders.getHeaderText());
                assertEquals(List.of("plugins.settings", "plugins.workspaceRoot", "plugins.workspaceRevoke"),
                        actions(folders).stream().map(Button::getId).toList());
                actions(folders).forEach(Button::fire);
                folders.close();
                network.editorOptions(false, () -> fail(), () -> fail(), () -> fail());
                network.network("Service", () -> calls.add("configure"), false, () -> fail());
                network.show();
                assertEquals("example.network", network.getHeaderText());
                assertEquals(2, actions(network).size());
                assertEquals("Service…", actions(network).getFirst().getText());
                assertTrue(actions(network).getLast().isDisabled());
                actions(network).getFirst().fire();
                assertEquals(List.of("settings", "grant", "revoke", "configure"), calls);
            } finally { folders.close(); network.close(); }
        });
    }

    @Test void resetRequiresExplicitConfirmationAndDefaultsToCancel() {
        var calls = new ArrayList<String>();
        var details = FxTestUtil.callAndWait(() -> {
            var value = dialog("example.network", Set.of("net.http.async"), true);
            value.network(null, () -> fail(), true, () -> calls.add("clear"));
            value.show();
            return value;
        });
        try {
            for (String choice : List.of("cancel", "escape", "close", "confirm")) {
                javafx.application.Platform.runLater(() -> actions(details).getLast().fire());
                FxTestUtil.runAndWait(() -> {
                    var stage = Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                            .filter(window -> window.getOwner() == details.ownerWindow()).findFirst().orElseThrow();
                    var pane = (DialogPane) stage.getScene().getRoot();
                    try {
                        assertEquals("example.network", pane.getHeaderText());
                        var cancel = (Button) pane.lookupButton(DialogButtons.CANCEL);
                        var confirm = (Button) pane.lookupButton(pane.getButtonTypes().getLast());
                        assertTrue(cancel.isDefaultButton());
                        assertFalse(confirm.isDefaultButton());
                        switch (choice) {
                            case "cancel" -> cancel.fire();
                            case "escape" -> pane.fireEvent(new javafx.scene.input.KeyEvent(
                                    javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.ESCAPE,
                                    false, false, false, false));
                            case "close" -> stage.fireEvent(new javafx.stage.WindowEvent(stage,
                                    javafx.stage.WindowEvent.WINDOW_CLOSE_REQUEST));
                            case "confirm" -> confirm.fire();
                            default -> fail();
                        }
                        assertFalse(stage.isShowing());
                    } finally { stage.hide(); }
                });
                FxTestUtil.flushFxEvents();
                assertEquals(choice.equals("confirm") ? List.of("clear") : List.of(), calls);
            }
        } finally { FxTestUtil.runAndWait(details::close); }
    }

    @Test void inactiveOrUnverifiedPackagesCannotGrantFolderAccessOrRunSettings() {
        FxTestUtil.runAndWait(() -> {
            for (var details : List.of(dialog("example.inactive", Set.of("workspace.files.write", "settings"), false),
                    new PluginConfigurationDialog(null, "example.denied", null, false))) {
                details.editorOptions(true, () -> fail(), () -> fail(), () -> fail());
                assertTrue(actions(details).isEmpty());
            }
        });
    }
}
