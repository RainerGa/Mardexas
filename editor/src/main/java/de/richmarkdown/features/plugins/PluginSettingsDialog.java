/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.ui.AccessibilityOptions;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginSettings;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Host-rendered settings form. Plugin text is displayed literally and never interpreted as markup. */
public final class PluginSettingsDialog extends Dialog<Void> {
    private final PluginSettings.Schema schema;
    private final Supplier<CompletionStage<PluginSettings.Snapshot>> read;
    private final Function<PluginSettings.Update, CompletionStage<PluginSettings.Snapshot>> write;
    private final Map<String, String> dataFields = new HashMap<>();
    private final Map<String, Supplier<String>> readers = new HashMap<>();
    private final Map<String, Consumer<String>> writers = new HashMap<>();
    private final GridPane form = new GridPane();
    private final Label status = new Label();
    private final Button reload = new Button(I18n.text("plugins.settings.reload"));
    private final Button defaults = new Button(I18n.text("plugins.settings.defaults"));
    private final Button save;
    private long revision = -1;
    private long generation;
    private boolean loading;
    private boolean disposed;

    /** Creates a form with asynchronous host services. Call and show on FX. */
    public PluginSettingsDialog(Window owner, String pluginId, PluginSettings.Schema schema,
            Supplier<CompletionStage<PluginSettings.Snapshot>> read,
            Function<PluginSettings.Update, CompletionStage<PluginSettings.Snapshot>> write) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("Requires JavaFX application thread");
        this.schema = java.util.Objects.requireNonNull(schema);
        this.read = java.util.Objects.requireNonNull(read);
        this.write = java.util.Objects.requireNonNull(write);
        if (owner != null) initOwner(owner);
        AccessibilityOptions.applyDialogFont(this);
        setTitle(I18n.text("plugins.settings") + " — " + pluginId);
        setHeaderText(pluginId);
        setResizable(true);
        form.setHgap(12); form.setVgap(10);
        int row = 0;
        for (var field : schema.fields()) {
            if (field.type() == PluginSettings.Type.DATA) continue;
            Node control = control(field);
            control.setId("plugin-setting-" + field.key());
            var label = new Label(field.title());
            label.setMnemonicParsing(false); label.setLabelFor(control);
            form.addRow(row++, label, control);
        }
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true); scroll.setPrefViewportHeight(320);
        status.setWrapText(true); status.setId("plugin-settings-status");
        reload.setId("plugin-settings-reload"); defaults.setId("plugin-settings-defaults");
        reload.setOnAction(event -> load());
        defaults.setOnAction(event -> { setValues(schema.resolve(Map.of())); validateForm(); });
        var content = new VBox(12, scroll, new HBox(8, reload, defaults), status);
        content.setPrefWidth(560);
        getDialogPane().setContent(content);
        getDialogPane().getButtonTypes().addAll(DialogButtons.OK, DialogButtons.CANCEL);
        save = (Button) getDialogPane().lookupButton(DialogButtons.OK);
        save.setId("plugin-settings-save");
        save.addEventFilter(ActionEvent.ACTION, event -> { event.consume(); persist(); });
        save.setDisable(true);
        setOnShown(event -> load());
        setOnHidden(event -> { disposed = true; generation++; });
    }

    private Node control(PluginSettings.Field field) {
        if (field.type() == PluginSettings.Type.BOOLEAN) {
            var check = new CheckBox();
            readers.put(field.key(), () -> Boolean.toString(check.isSelected()));
            writers.put(field.key(), value -> check.setSelected(Boolean.parseBoolean(value)));
            check.selectedProperty().addListener((observable, oldValue, newValue) -> validateForm());
            return check;
        }
        if (field.type() == PluginSettings.Type.CHOICE) {
            var choice = new ComboBox<String>(); choice.getItems().setAll(field.choices());
            readers.put(field.key(), choice::getValue); writers.put(field.key(), choice::setValue);
            choice.valueProperty().addListener((observable, oldValue, newValue) -> validateForm());
            return choice;
        }
        var text = new TextField();
        text.setTextFormatter(new TextFormatter<String>(change -> change.getControlNewText().length() <= 1024 ? change : null));
        readers.put(field.key(), text::getText); writers.put(field.key(), text::setText);
        text.textProperty().addListener((observable, oldValue, newValue) -> validateForm());
        return text;
    }

    private Map<String, String> values() {
        var values = new HashMap<>(dataFields); readers.forEach((key, reader) -> values.put(key, reader.get()));
        schema.validate(values);
        return Map.copyOf(values);
    }

    private void setValues(Map<String, String> values) { writers.forEach((key, setter) -> setter.accept(values.get(key))); }

    private void validateForm() {
        if (save == null || loading || disposed) return;
        try {
            values(); save.setDisable(revision < 0);
            if (revision >= 0) status.setText("");
        } catch (IllegalArgumentException invalid) {
            save.setDisable(true); status.setText(I18n.text("plugins.settings.invalid"));
        }
    }

    private void setLoading(boolean value) {
        loading = value; form.setDisable(value); reload.setDisable(value); defaults.setDisable(value || revision < 0);
        save.setDisable(true);
        if (value) status.setText(I18n.text("plugins.settings.loading"));
    }

    private void load() {
        if (disposed || loading) return;
        long request = ++generation;
        setLoading(true);
        try {
            read.get().whenComplete((snapshot, failure) -> Platform.runLater(() -> {
                if (disposed || generation != request) return;
                if (failure != null || snapshot == null) { unavailable(); return; }
                try {
                    schema.validate(snapshot.values());
                    revision = snapshot.revision();
                    for (var field : schema.fields()) {
                        if (field.type() == PluginSettings.Type.DATA) dataFields.put(field.key(), snapshot.values().get(field.key()));
                    }
                    setValues(snapshot.values());
                    setLoading(false); validateForm();
                } catch (IllegalArgumentException invalid) { unavailable(); }
            }));
        } catch (RuntimeException failure) { unavailable(); }
    }

    private void persist() {
        if (disposed || loading || revision < 0) return;
        PluginSettings.Update update;
        try { update = new PluginSettings.Update(revision, values()); }
        catch (IllegalArgumentException invalid) { validateForm(); return; }
        long request = ++generation;
        setLoading(true);
        try {
            write.apply(update).whenComplete((snapshot, failure) -> Platform.runLater(() -> {
                if (disposed || generation != request) return;
                if (failure != null) unavailable(); else close();
            }));
        } catch (RuntimeException failure) { unavailable(); }
    }

    private void unavailable() {
        revision = -1; setLoading(false); status.setText(I18n.text("plugins.settings.unavailable"));
    }
}
