/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginServicePolicy;
import de.richmarkdown.plugins.runtime.PluginRegistry.HttpEndpointConfiguration;
import de.richmarkdown.ui.dialogs.DialogButtons;
import java.util.Optional;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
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

    @Test void namedProfilesCanBeSelectedEditedAndRemovedOnlyWithConfirmation(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        String id = "example.network";
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new de.richmarkdown.plugins.PluginPolicy(java.util.Map.of("publisher", key.getPublic()),
                Set.of(id), Set.of(), Set.of("net.http.async"));
        var manifest = """
                {"id":"example.network","version":"1","apiVersion":2,"minimumApiRevision":7,
                 "publisher":"publisher","entryPoint":"example.Tools","permissions":["net.http.async"],
                 "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/api",
                 "parameterLabel":"Service ID","parameterExample":"example-service"}}
                """;
        var store = new de.richmarkdown.plugins.runtime.PluginStore(directory.resolve("store"));
        var archive = de.richmarkdown.plugins.PluginPackager.sign(
                manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8), new byte[0], key.getPrivate());
        store.install(archive, id, policy);
        var services = policy.withExternalServices(java.util.Map.of(id, Set.of(
                new PluginServicePolicy.Endpoint("https://example.org", "/api"))));
        try (var registry = new de.richmarkdown.plugins.runtime.PluginRegistry(store, services,
                verified -> { throw new AssertionError("Profile configuration must not launch a plugin"); },
                event -> { }, java.time.Duration.ofSeconds(2))) {
            var owner = FxTestUtil.callAndWait(() -> {
                var stage = new javafx.stage.Stage();
                stage.setScene(new javafx.scene.Scene(new TextField(), 200, 80));
                stage.show();
                return stage;
            });
            try {
                Runnable configure = () -> PluginManager.configureNetwork(owner, registry, id);
                javafx.application.Platform.runLater(configure);
                FxTestUtil.runAndWait(() -> {
                    var name = shownDialog();
                    ((TextField) name.lookup(".text-field")).setText("  First  ");
                    ((Button) name.lookupButton(ButtonType.OK)).fire();
                });
                FxTestUtil.runAndWait(() -> {
                    var form = shownDialog();
                    assertEquals("https://example.org/api", ((TextField) form.lookup("#plugin-http-url")).getText());
                    ((TextField) form.lookup("#plugin-http-parameter")).setText("one");
                    ((Button) form.lookupButton(DialogButtons.OK)).fire();
                });
                FxTestUtil.flushFxEvents();
                assertEquals(Set.of("First"), registry.networkProfiles(id).keySet());
                assertEquals("one", registry.httpEndpointConfiguration(id).orElseThrow().parameter());
                registry.configureNamedNetworkProfile(id, null, "Second", "https://example.org/api", "", false, "two");
                javafx.application.Platform.runLater(configure);
                FxTestUtil.runAndWait(() -> {
                    var picker = shownDialog();
                    var choices = (ListView<?>) picker.getContent();
                    assertEquals("Second", choices.getSelectionModel().getSelectedItem());
                    choices.getSelectionModel().select(choices.getItems().indexOf("First"));
                    ((Button) picker.lookupButton(picker.getButtonTypes().getFirst())).fire();
                });
                FxTestUtil.flushFxEvents();
                assertEquals("one", registry.httpEndpointConfiguration(id).orElseThrow().parameter());
                javafx.application.Platform.runLater(configure);
                FxTestUtil.runAndWait(() -> {
                    var picker = shownDialog();
                    ((Button) picker.lookupButton(picker.getButtonTypes().get(1))).fire();
                });
                FxTestUtil.runAndWait(() -> {
                    var name = shownDialog();
                    assertEquals("First", ((TextField) name.lookup(".text-field")).getText());
                    ((TextField) name.lookup(".text-field")).setText("Renamed");
                    ((Button) name.lookupButton(ButtonType.OK)).fire();
                });
                FxTestUtil.runAndWait(() -> {
                    var form = shownDialog();
                    assertEquals("one", ((TextField) form.lookup("#plugin-http-parameter")).getText());
                    ((TextField) form.lookup("#plugin-http-parameter")).setText("updated");
                    ((Button) form.lookupButton(DialogButtons.OK)).fire();
                });
                FxTestUtil.flushFxEvents();
                assertEquals(Set.of("Renamed", "Second"), registry.networkProfiles(id).keySet());
                assertEquals("updated", registry.httpEndpointConfiguration(id).orElseThrow().parameter());
                for (boolean accept : List.of(false, true)) {
                    javafx.application.Platform.runLater(configure);
                    FxTestUtil.runAndWait(() -> {
                        var picker = shownDialog();
                        ((Button) picker.lookupButton(picker.getButtonTypes().get(3))).fire();
                    });
                    FxTestUtil.runAndWait(() -> {
                        var confirm = shownDialog();
                        assertEquals(id + " — Renamed", confirm.getHeaderText());
                        var choice = accept ? confirm.getButtonTypes().stream()
                                .filter(type -> type != DialogButtons.CANCEL).findFirst().orElseThrow()
                                : DialogButtons.CANCEL;
                        ((Button) confirm.lookupButton(choice)).fire();
                    });
                    FxTestUtil.flushFxEvents();
                    assertEquals(!accept, registry.networkProfiles(id).containsKey("Renamed"));
                }
                assertEquals(Set.of("Second"), registry.networkProfiles(id).keySet());
            } finally {
                FxTestUtil.hideAllWindows();
            }
        }
    }

    private static DialogPane shownDialog() {
        return javafx.stage.Window.getWindows().stream().filter(javafx.stage.Window::isShowing)
                .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                .map(DialogPane.class::cast).findFirst().orElseThrow();
    }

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

    @Test void discoveryIgnoresStaleResultsRecoversAfterFailuresAndAcceptsOnlyAChosenParameter() throws Exception {
        String address = "https://example.org/chat/completions";
        var description = new de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration(
                "Service", address, "Model", "default-model");
        var pending = new AtomicReference<CompletableFuture<List<String>>>();
        var saved = new AtomicReference<String>();
        var dialog = FxTestUtil.callAndWait(() -> PluginNetworkDialog.create(null, "example.network",
                Optional.of(new HttpEndpointConfiguration(address, true, "existing")), false, Set.of(), description,
                (url, key, keep, parameter) -> saved.set(parameter), (url, key, keep) -> {
                    if (pending.get() == null) throw new IllegalStateException("Unavailable");
                    assertEquals(address, url);
                    assertTrue(keep);
                    return pending.get();
                }));
        try {
            FxTestUtil.runAndWait(() -> {
                dialog.show();
                var pane = dialog.getDialogPane();
                var discover = discoveryButton(pane);
                var field = (TextField) pane.lookup("#plugin-http-url");
                var error = (Label) pane.lookup(".rme-validation-error");
                discover.fire();
                assertEquals(I18n.text("plugins.http.discoveryFailed"), error.getText());
                pending.set(new CompletableFuture<>());
                discover.fire();
                assertTrue(discover.isDisabled());
                field.setText("https://other.example.org/chat/completions");
                pending.get().complete(List.of("stale"));
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                var discover = discoveryButton(pane);
                assertFalse(discover.isDisabled());
                assertEquals("existing", ((TextField) pane.lookup("#plugin-http-parameter")).getText());
                ((TextField) pane.lookup("#plugin-http-url")).setText(address);
                pending.set(CompletableFuture.failedFuture(new java.io.IOException("Failed")));
                discover.fire();
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                assertEquals(I18n.text("plugins.http.discoveryFailed"), ((Label) pane.lookup(".rme-validation-error")).getText());
                pending.set(CompletableFuture.completedFuture(List.of("first", "second")));
                discoveryButton(pane).fire();
            });
            GuiTestSupport.awaitCondition(() -> parameterPicker() != null, "Discovery must show the parameter picker");
            FxTestUtil.runAndWait(() -> {
                var picker = parameterPicker();
                var choices = (ComboBox<?>) picker.lookup(".combo-box");
                assertEquals("first", choices.getValue());
                choices.getSelectionModel().selectLast();
                ((Button) picker.lookupButton(ButtonType.OK)).fire();
            });
            FxTestUtil.flushFxEvents();
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                assertEquals("second", ((TextField) pane.lookup("#plugin-http-parameter")).getText());
                ((Button) pane.lookupButton(DialogButtons.OK)).fire();
                assertEquals("second", saved.get());
            });
        } finally {
            FxTestUtil.hideAllWindows();
        }
    }

    private static Button discoveryButton(DialogPane pane) {
        return pane.lookupAll(".button").stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> I18n.text("plugins.http.discover").equals(button.getText())).findFirst().orElseThrow();
    }

    private static DialogPane parameterPicker() {
        return javafx.stage.Window.getWindows().stream().filter(javafx.stage.Window::isShowing)
                .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(pane -> "Model".equals(pane.getHeaderText())).findFirst().orElse(null);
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
