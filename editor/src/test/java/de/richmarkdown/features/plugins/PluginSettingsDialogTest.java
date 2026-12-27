/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.plugins.PluginSettings;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class PluginSettingsDialogTest {
    private PluginSettingsDialog dialog;
    private static final PluginSettings.Schema SCHEMA = new PluginSettings.Schema(List.of(
            new PluginSettings.Field("count", "Count <literal>", PluginSettings.Type.INTEGER, "2", 1L, 10L, List.of()),
            new PluginSettings.Field("enabled", "Enabled", PluginSettings.Type.BOOLEAN, "true", null, null, List.of()),
            new PluginSettings.Field("text", "Text", PluginSettings.Type.TEXT, "Default 😀", null, null, List.of()),
            new PluginSettings.Field("mode", "Mode", PluginSettings.Type.CHOICE, "A", null, null, List.of("A", "B"))));

    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { if (dialog != null) dialog.close(); }); }
    private Button button(String id) { return (Button) dialog.getDialogPane().lookup("#plugin-settings-" + id); }
    private TextField count() { return (TextField) dialog.getDialogPane().lookup("#plugin-setting-count"); }
    private static PluginSettings.Snapshot snapshot(long revision) { return new PluginSettings.Snapshot(revision, SCHEMA.resolve(Map.of())); }

    @Test void rendersValidatedLiteralControlsAndSavesOneCompleteRevisionCheckedReplacement() {
        var loaded = new CompletableFuture<PluginSettings.Snapshot>();
        var saved = new CompletableFuture<PluginSettings.Snapshot>();
        var received = new AtomicReference<PluginSettings.Update>();
        FxTestUtil.runAndWait(() -> {
            dialog = new PluginSettingsDialog(null, "test.plugin", SCHEMA, () -> loaded, update -> {
                received.set(update); return saved;
            });
            dialog.show(); assertTrue(button("save").isDisabled());
        });
        loaded.complete(snapshot(5)); FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertEquals("2", count().getText());
            assertTrue(((CheckBox)dialog.getDialogPane().lookup("#plugin-setting-enabled")).isSelected());
            ComboBox<?> choice = (ComboBox<?>) dialog.getDialogPane().lookup("#plugin-setting-mode");
            assertFalse(choice.isEditable()); assertEquals("A", choice.getValue());
            assertFalse(button("save").isDisabled());
            choice.setValue(null); assertTrue(button("save").isDisabled());
            choice.getSelectionModel().select(0); assertFalse(button("save").isDisabled());
            count().setText("11"); assertTrue(button("save").isDisabled());
            count().setText("03"); assertTrue(button("save").isDisabled());
            count().setText("3"); button("save").fire();
            assertTrue(dialog.isShowing()); assertTrue(button("save").isDisabled());
            assertEquals(5, received.get().expectedRevision());
            assertEquals("3", received.get().values().get("count"));
            assertEquals(4, received.get().values().size());
        });
        saved.complete(new PluginSettings.Snapshot(6, received.get().values())); FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> assertFalse(dialog.isShowing()));
    }

    @Test void conflictRequiresReloadAndDefaultsAreLocalUntilSave() {
        var current = new AtomicReference<>(snapshot(4));
        var received = new AtomicReference<PluginSettings.Update>();
        FxTestUtil.runAndWait(() -> {
            dialog = new PluginSettingsDialog(null, "test.plugin", SCHEMA, () -> CompletableFuture.completedFuture(current.get()), update -> {
                received.set(update); return CompletableFuture.failedFuture(new java.util.ConcurrentModificationException());
            }); dialog.show();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> { count().setText("9"); button("save").fire(); });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertTrue(dialog.isShowing()); assertEquals("9", count().getText());
            assertTrue(button("save").isDisabled()); assertTrue(button("defaults").isDisabled());
            current.set(new PluginSettings.Snapshot(5, Map.of("count","7","enabled","false","text","Other","mode","B")));
            button("reload").fire();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertEquals("7", count().getText()); assertFalse(button("save").isDisabled());
            button("defaults").fire(); assertEquals("2", count().getText());
            assertEquals(4, received.get().expectedRevision(), "Defaults must not write storage");
            button("save").fire(); assertEquals(5, received.get().expectedRevision());
        });
        FxTestUtil.flushFxEvents();
    }

    @Test void pluginManagedDataStaysHiddenAndSurvivesDefaults() {
        var fields = new java.util.ArrayList<>(SCHEMA.fields());
        fields.add(new PluginSettings.Field("data", "Stored data", PluginSettings.Type.DATA, "", null, null, List.of()));
        var schema = new PluginSettings.Schema(fields);
        var received = new AtomicReference<PluginSettings.Update>();
        FxTestUtil.runAndWait(() -> {
            dialog = new PluginSettingsDialog(null, "test.plugin", schema,
                    () -> CompletableFuture.completedFuture(new PluginSettings.Snapshot(3, schema.resolve(Map.of("data", "stored", "count", "9")))),
                    update -> {
                        received.set(update);
                        return CompletableFuture.completedFuture(new PluginSettings.Snapshot(4, update.values()));
                    });
            dialog.show();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertNull(dialog.getDialogPane().lookup("#plugin-setting-data"));
            button("defaults").fire();
            button("save").fire();
            assertEquals("2", received.get().values().get("count"));
            assertEquals("stored", received.get().values().get("data"));
        });
        FxTestUtil.flushFxEvents();
    }

    @Test void cancellationIgnoresLateCompletionAndFailedReadsCanBeRetried() {
        var loaded = new CompletableFuture<PluginSettings.Snapshot>();
        FxTestUtil.runAndWait(() -> {
            dialog = new PluginSettingsDialog(null, "test.plugin", SCHEMA, () -> loaded,
                    update -> CompletableFuture.failedFuture(new AssertionError("Unexpected write")));
            dialog.show(); ((Button)dialog.getDialogPane().lookupButton(DialogButtons.CANCEL)).fire();
            assertFalse(dialog.isShowing());
        });
        loaded.complete(snapshot(1)); FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> { assertFalse(dialog.isShowing()); assertEquals("", count().getText()); });
        var next = new AtomicReference<CompletableFuture<PluginSettings.Snapshot>>(CompletableFuture.failedFuture(new SecurityException()));
        FxTestUtil.runAndWait(() -> {
            dialog = new PluginSettingsDialog(null, "test.plugin", SCHEMA, next::get,
                    update -> CompletableFuture.failedFuture(new AssertionError("Unexpected write")));
            dialog.show();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertTrue(button("save").isDisabled()); assertFalse(button("reload").isDisabled());
            next.set(CompletableFuture.completedFuture(null)); button("reload").fire();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertTrue(button("save").isDisabled()); assertFalse(button("reload").isDisabled());
            next.set(CompletableFuture.completedFuture(snapshot(2))); button("reload").fire();
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> assertFalse(button("save").isDisabled()));
    }
}
