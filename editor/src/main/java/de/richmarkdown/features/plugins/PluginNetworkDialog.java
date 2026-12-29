/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.ui.AccessibilityOptions;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginServicePolicy;
import de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration;
import de.richmarkdown.plugins.runtime.PluginRegistry.HttpEndpointConfiguration;
import de.richmarkdown.ui.dialogs.DialogButtons;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import javafx.scene.control.*;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/** Plugin-specific endpoint configuration. Previously stored credentials stay in the broker. */
final class PluginNetworkDialog {
    private PluginNetworkDialog() { }

    private static void focusOnOpen(Dialog<?> dialog, Control target) {
        // showAndWait can fire DIALOG_SHOWN before the native window is visible.
        dialog.setOnShown(event -> javafx.application.Platform.runLater(() -> {
            if (!dialog.isShowing()) return;
            target.getScene().getWindow().requestFocus();
            target.requestFocus();
            if (target instanceof TextField field) field.selectAll();
        }));
    }

    static Dialog<ButtonType> profilePicker(Window owner, NetworkConfiguration description, ListView<String> choices) {
        var picker = new Dialog<ButtonType>();
        picker.initOwner(owner);
        AccessibilityOptions.applyDialogFont(picker);
        picker.setTitle(description == null ? I18n.text("plugins.http.configure") : description.title());
        choices.setPrefSize(380, 160);
        picker.getDialogPane().setContent(choices);
        focusOnOpen(picker, choices);
        return picker;
    }

    static TextInputDialog profileName(Window owner, String selected) {
        var dialog = new TextInputDialog(selected == null ? "Default" : selected);
        dialog.initOwner(owner);
        AccessibilityOptions.applyDialogFont(dialog);
        dialog.setTitle(I18n.text("plugins.http.configure"));
        dialog.setHeaderText(I18n.text("plugins.http.profileName"));
        focusOnOpen(dialog, dialog.getEditor());
        return dialog;
    }

    static ChoiceDialog<String> parameterPicker(Window owner, String label, String current, List<String> names) {
        var choice = new ChoiceDialog<>(names.contains(current) ? current : names.getFirst(), names);
        choice.initOwner(owner);
        AccessibilityOptions.applyDialogFont(choice);
        choice.setTitle(I18n.text("plugins.http.discover"));
        choice.setHeaderText(label);
        focusOnOpen(choice, (ComboBox<?>) choice.getDialogPane().lookup(".combo-box"));
        return choice;
    }


    @FunctionalInterface
    interface Configure {
        void apply(String url, String credential, boolean keepCredential);
    }

    @FunctionalInterface
    interface ConfigureProfile {
        void apply(String url, String credential, boolean keepCredential, String parameter);
    }

    @FunctionalInterface
    interface Discover {
        java.util.concurrent.CompletionStage<java.util.List<String>> apply(String url, String credential, boolean keepCredential);
    }

    static boolean configurable(Set<String> permissions, boolean managed, Set<PluginServicePolicy.Endpoint> endpoints) {
        return permissions.contains("net.http.async") && (!managed || !endpoints.isEmpty());
    }

    static Dialog<ButtonType> create(Window owner, String pluginId, Optional<HttpEndpointConfiguration> current,
            boolean managed, Set<PluginServicePolicy.Endpoint> endpoints, Configure configure) {
        return create(owner, pluginId, current, managed, endpoints, null,
                (url, credential, keep, parameter) -> configure.apply(url, credential, keep));
    }

    static Dialog<ButtonType> create(Window owner, String pluginId, Optional<HttpEndpointConfiguration> current,
            boolean managed, Set<PluginServicePolicy.Endpoint> endpoints, NetworkConfiguration description,
            ConfigureProfile configure) {
        return create(owner, pluginId, current, managed, endpoints, description, configure, null);
    }

    static Dialog<ButtonType> create(Window owner, String pluginId, Optional<HttpEndpointConfiguration> current,
            boolean managed, Set<PluginServicePolicy.Endpoint> endpoints, NetworkConfiguration description,
            ConfigureProfile configure, Discover discover) {
        var dialog = new Dialog<ButtonType>();
        dialog.initOwner(owner);
        AccessibilityOptions.applyDialogFont(dialog);
        dialog.setTitle(description == null ? I18n.text("plugins.http.configure") : description.title());
        dialog.setHeaderText(pluginId);
        dialog.setResizable(true);

        var approved = endpoints.stream().map(value -> value.origin() + value.path()).sorted().toList();
        var url = new TextField(current.map(HttpEndpointConfiguration::url)
                .orElse(approved.size() == 1 ? approved.getFirst() : ""));
        url.setId("plugin-http-url");
        focusOnOpen(dialog, url);
        String endpointExample = description == null ? "https://example.org/api/service" : description.endpointExample();
        url.setPromptText(endpointExample);
        var parameter = new TextField(current.map(HttpEndpointConfiguration::parameter).orElse(""));
        parameter.setId("plugin-http-parameter");
        if (description != null) parameter.setPromptText(description.parameterExample());
        var key = new PasswordField();
        key.setId("plugin-http-credential");
        boolean stored = current.map(HttpEndpointConfiguration::credentialConfigured).orElse(false);
        var removeKey = new CheckBox(I18n.text("plugins.http.removeCredential"));
        removeKey.setId("plugin-http-remove-credential");
        removeKey.setVisible(stored);
        removeKey.managedProperty().bind(removeKey.visibleProperty());
        var credentialStatus = wrapped(I18n.text(stored ? "plugins.http.credentialStored" : "plugins.http.credentialNone"));
        var error = wrapped("");
        error.getStyleClass().add("rme-validation-error");
        error.visibleProperty().bind(error.textProperty().isNotEmpty());
        error.managedProperty().bind(error.visibleProperty());

        var content = new VBox(8, wrapped(I18n.text(current.isPresent()
                ? "plugins.http.configured" : "plugins.http.unconfigured")));
        if (managed) {
            content.getChildren().add(wrapped(I18n.text("plugins.http.allowed") + "\n" + String.join("\n", approved)));
        }
        var endpointLabel = new Label(I18n.text("plugins.http.endpoint"));
        endpointLabel.setLabelFor(url);
        var credentialLabel = new Label(I18n.text("plugins.http.credential"));
        credentialLabel.setLabelFor(key);
        content.getChildren().addAll(endpointLabel, url, example(endpointExample));
        if (description != null) {
            var parameterLabel = new Label(description.parameterLabel());
            parameterLabel.setLabelFor(parameter);
            content.getChildren().addAll(parameterLabel, parameter, example(description.parameterExample()));
        }
        content.getChildren().addAll(credentialLabel, key, credentialStatus, removeKey);
        if (discover != null && description != null && description.endpointExample().endsWith("/chat/completions")) {
            var discoverButton = new Button(I18n.text("plugins.http.discover"));
            discoverButton.disableProperty().bind(url.textProperty().isEmpty());
            discoverButton.setOnAction(event -> {
                String address = url.getText().strip();
                boolean keep = stored && !removeKey.isSelected() && key.getText().isEmpty()
                        && current.map(value -> value.url().equals(address)).orElse(false);
                discoverButton.disableProperty().unbind();
                discoverButton.setDisable(true);
                error.setText("");
                try {
                    discover.apply(address, key.getText(), keep).whenComplete((names, failure) -> javafx.application.Platform.runLater(() -> {
                        if (!dialog.isShowing()) return;
                        discoverButton.disableProperty().bind(url.textProperty().isEmpty());
                        if (!address.equals(url.getText().strip())) return;
                        if (failure != null || names == null || names.isEmpty()) {
                            error.setText(I18n.text("plugins.http.discoveryFailed"));
                            return;
                        }
                        var choice = parameterPicker(dialog.getDialogPane().getScene().getWindow(),
                                description.parameterLabel(), parameter.getText(), names);
                        choice.showAndWait().ifPresent(parameter::setText);
                    }));
                } catch (RuntimeException unavailable) {
                    discoverButton.disableProperty().bind(url.textProperty().isEmpty());
                    error.setText(I18n.text("plugins.http.discoveryFailed"));
                }
            });
            content.getChildren().add(discoverButton);
        }
        content.getChildren().addAll(
                wrapped(I18n.text("plugins.http.session")), error);
        content.setPrefWidth(530);
        dialog.getDialogPane().setContent(content);
        dialog.getDialogPane().getButtonTypes().addAll(DialogButtons.OK, DialogButtons.CANCEL);
        var ok = (Button) dialog.getDialogPane().lookupButton(DialogButtons.OK);
        ok.disableProperty().bind(description == null ? url.textProperty().isEmpty()
                : url.textProperty().isEmpty().or(parameter.textProperty().isEmpty()));
        ok.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            String address = url.getText().strip();
            boolean keep = stored && !removeKey.isSelected() && key.getText().isEmpty()
                    && current.map(value -> value.url().equals(address)).orElse(false);
            try {
                configure.apply(address, key.getText(), keep, description == null ? "" : parameter.getText().strip());
            } catch (IllegalArgumentException invalid) {
                error.setText(I18n.text("plugins.http.invalid"));
                event.consume();
            } catch (SecurityException denied) {
                error.setText(I18n.text("plugins.http.denied"));
                event.consume();
            } catch (IllegalStateException changed) {
                error.setText(I18n.text("plugins.http.changed"));
                event.consume();
            }
        });
        dialog.setOnHidden(event -> key.clear());
        return dialog;
    }

    private static Label example(String value) {
        return wrapped(I18n.text("plugins.http.example") + " " + value);
    }

    private static Label wrapped(String text) {
        var label = new Label(text);
        label.setWrapText(true);
        return label;
    }
}
