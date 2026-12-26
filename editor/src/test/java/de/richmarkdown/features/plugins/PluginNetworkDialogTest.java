/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginServicePolicy;
import de.richmarkdown.plugins.runtime.PluginRegistry.HttpEndpointConfiguration;
import de.richmarkdown.ui.dialogs.DialogButtons;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.robot.Robot;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PluginNetworkDialogTest {
    private static final String URL = "http://192.168.10.10:1234/v1/completions";
    private static final Set<PluginServicePolicy.Endpoint> APPROVED = Set.of(
            new PluginServicePolicy.Endpoint("http://192.168.10.10:1234", "/v1/completions"));

    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void networkDialogsAcceptKeyboardInputWithoutAClick() {
        var owner = FxTestUtil.callAndWait(() -> {
            var stage = new javafx.stage.Stage();
            stage.setScene(new javafx.scene.Scene(new TextField(), 200, 80));
            stage.show();
            return stage;
        });
        try {
            checkFocus(() -> {
                var list = new ListView<String>();
                list.getItems().addAll("First", "Second");
                list.getSelectionModel().selectFirst();
                var picker = PluginNetworkDialog.profilePicker(owner, null, list);
                picker.getDialogPane().getButtonTypes().addAll(DialogButtons.OK, DialogButtons.CANCEL);
                return picker;
            }, ".list-view", null);
            checkFocus(() -> PluginNetworkDialog.profileName(owner, "Existing"), ".text-field", "Existing");
            checkFocus(() -> PluginNetworkDialog.profileName(owner, null), ".text-field", "Default");
            checkFocus(() -> PluginNetworkDialog.create(owner, "example.network", Optional.empty(),
                    true, APPROVED, (url, key, keep) -> { }), "#plugin-http-url", URL);
            checkFocus(() -> PluginNetworkDialog.parameterPicker(owner, "Parameter", "Second",
                    java.util.List.of("First", "Second")), ".combo-box", null);
        } finally {
            FxTestUtil.runAndWait(owner::close);
        }
    }

    private static void checkFocus(java.util.function.Supplier<Dialog<?>> factory, String selector, String text) {
        var dialog = FxTestUtil.callAndWait(factory);
        try {
            // Exercise the same nested event loop as the profile workflow.
            javafx.application.Platform.runLater(dialog::showAndWait);
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var target = dialog.getDialogPane().lookup(selector);
                assertNotNull(target, selector);
                assertSame(target, target.getScene().getFocusOwner(), selector);
                assertTrue(target.isFocused(), selector);
                if (text != null) {
                    var field = (TextField) target;
                    assertEquals(text, field.getSelectedText());
                    new Robot().keyType(KeyCode.X);
                } else {
                    new Robot().keyType(target instanceof ListView<?> ? KeyCode.DOWN : KeyCode.UP);
                }
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var target = dialog.getDialogPane().lookup(selector);
                if (target instanceof ListView<?> list) {
                    assertEquals("Second", list.getSelectionModel().getSelectedItem());
                } else if (target instanceof ComboBox<?> combo) {
                    assertEquals("First", combo.getValue());
                } else {
                    assertEquals("x", ((TextField) target).getText());
                }
            });
        } finally {
            FxTestUtil.runAndWait(dialog::close);
        }
    }

    @Test void onlyAuthorizedAsyncNetworkPluginsCanConfigure() {
        assertFalse(PluginNetworkDialog.configurable(Set.of(), false, Set.of()));
        assertFalse(PluginNetworkDialog.configurable(Set.of("document.read"), true, APPROVED));
        assertFalse(PluginNetworkDialog.configurable(Set.of("net.http"), true, APPROVED));
        assertFalse(PluginNetworkDialog.configurable(Set.of("net.http.async"), true, Set.of()));
        assertTrue(PluginNetworkDialog.configurable(Set.of("net.http.async"), true, APPROVED));
        assertTrue(PluginNetworkDialog.configurable(Set.of("net.http.async"), false, Set.of()));
    }

    @Test void preselectsSingleManagedEndpointAndKeepsDialogOpenOnDenial() {
        FxTestUtil.runAndWait(() -> {
            var saved = new AtomicReference<String>();
            var dialog = PluginNetworkDialog.create(null, "example.network", Optional.empty(), true, APPROVED,
                    (url, key, keep) -> {
                        if (!URL.equals(url)) throw new SecurityException();
                        assertEquals("", key);
                        assertFalse(keep);
                        saved.set(url);
                    });
            try {
                dialog.show();
                var url = (TextField) dialog.getDialogPane().lookup("#plugin-http-url");
                var ok = (Button) dialog.getDialogPane().lookupButton(DialogButtons.OK);
                assertEquals(URL, url.getText());
                url.setText("https://denied.example.org/api");
                ok.fire();
                assertTrue(dialog.isShowing());
                assertNull(saved.get());
                assertTrue(dialog.getDialogPane().lookupAll(".label").stream()
                        .filter(Label.class::isInstance).map(Label.class::cast)
                        .anyMatch(label -> label.getText().equals(I18n.text("plugins.http.denied")) && label.isVisible()));
                url.setText(URL);
                ok.fire();
                assertEquals(URL, saved.get());
                assertFalse(dialog.isShowing());
            } finally { dialog.close(); }
        });
    }

    @Test void signedDescriptionShowsExamplesAndRestoresParameter() {
        FxTestUtil.runAndWait(() -> {
            var description = new de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration(
                    "Service configuration", "https://example.org/endpoint", "Service ID", "example-model");
            var current = Optional.of(new HttpEndpointConfiguration(URL, false, "configured-model"));
            var saved = new AtomicReference<String>();
            var dialog = PluginNetworkDialog.create(null, "example.network", current, true, APPROVED, description,
                    (url, key, keep, parameter) -> saved.set(parameter));
            try {
                dialog.show();
                assertEquals("Service configuration", dialog.getTitle());
                var parameter = (TextField) dialog.getDialogPane().lookup("#plugin-http-parameter");
                assertEquals("configured-model", parameter.getText());
                assertTrue(dialog.getDialogPane().lookupAll(".label").stream().filter(Label.class::isInstance)
                        .map(Label.class::cast).anyMatch(label -> label.getText().contains("example-model")));
                assertTrue(dialog.getDialogPane().lookupAll(".label").stream().filter(Label.class::isInstance)
                        .map(Label.class::cast).anyMatch(label -> label.getText().contains("https://example.org/endpoint")));
                var ok = (Button) dialog.getDialogPane().lookupButton(DialogButtons.OK);
                parameter.clear();
                assertTrue(ok.isDisabled());
                parameter.setText("new-model");
                ok.fire();
                assertEquals("new-model", saved.get());
            } finally { dialog.close(); }
        });
    }

    @Test void reopeningShowsCurrentAddressAndRetainsKeyOnlyForSameAddress() {
        FxTestUtil.runAndWait(() -> {
            var current = Optional.of(new HttpEndpointConfiguration("https://example.org/api", true));
            var keep = new AtomicReference<Boolean>();
            for (String address : new String[] { "https://example.org/api", "https://other.example.org/api" }) {
                var dialog = PluginNetworkDialog.create(null, "example.network", current, false, Set.of(),
                        (url, key, preserve) -> {
                            assertEquals(address, url);
                            assertEquals("", key);
                            keep.set(preserve);
                        });
                try {
                    dialog.show();
                    var url = (TextField) dialog.getDialogPane().lookup("#plugin-http-url");
                    assertEquals(current.orElseThrow().url(), url.getText());
                    var password = (PasswordField) dialog.getDialogPane().lookup("#plugin-http-credential");
                    assertEquals("", password.getText());
                    url.setText(address);
                    ((Button) dialog.getDialogPane().lookupButton(DialogButtons.OK)).fire();
                    assertEquals(current.orElseThrow().url().equals(address), keep.get());
                } finally { dialog.close(); }
            }
            var dialog = PluginNetworkDialog.create(null, "example.network", current, false, Set.of(),
                    (url, key, preserve) -> keep.set(preserve));
            try {
                dialog.show();
                ((CheckBox) dialog.getDialogPane().lookup("#plugin-http-remove-credential")).setSelected(true);
                ((Button) dialog.getDialogPane().lookupButton(DialogButtons.OK)).fire();
                assertEquals(Boolean.FALSE, keep.get());
            } finally { dialog.close(); }
        });
    }
}
