/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** Desktop-owned management. Embedded hosts explicitly opt in using EditorPlugins instead. */
public final class PluginManager implements AutoCloseable {
    private static final Object KEY = new Object();
    private final EditorWindow window;
    private final Dialog<Void> dialog = new Dialog<>();
    private final ListView<String> packages = new ListView<>();
    private final Label status = new Label();
    private final HBox buttons = new HBox(8);
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "plugin-management"); thread.setDaemon(true); return thread;
    });
    private volatile PluginRegistry registry;
    private volatile PluginPolicy policy;
    private PluginStore store;
    private EditorPlugins plugins;
    private volatile boolean closed;
    private boolean busy;

    /** Shows the per-window manager without automatically activating packages. */
    public static void show(EditorWindow window) {
        PluginManager manager = (PluginManager) window.getProperties().get(KEY);
        if (manager == null) {
            manager = new PluginManager(window);
            window.getProperties().put(KEY, manager);
        }
        manager.dialog.show();
    }

    private PluginManager(EditorWindow window) {
        this.window = window;
        dialog.initOwner(window.getDialogOwner());
        dialog.setTitle(I18n.text("plugins.manage"));
        dialog.setHeaderText(I18n.text("plugins.header"));
        dialog.setResizable(true);
        dialog.getDialogPane().getButtonTypes().add(DialogButtons.CLOSE);
        status.setWrapText(true);
        var content = new VBox(10, packages, buttons, status);
        content.setPrefSize(720, 400);
        VBox.setVgrow(packages, Priority.ALWAYS);
        dialog.getDialogPane().setContent(content);
        addButton("plugins.install", this::install);
        addButton("plugins.enable", () -> selected(id -> plugins.enable(id)));
        addButton("plugins.disable", () -> selected(id -> {
            plugins.disable(id); return CompletableFuture.completedFuture(null);
        }));
        addButton("plugins.remove", () -> selected(id -> {
            plugins.disable(id); return registry.uninstall(id);
        }));
        addButton("plugins.workspaceRoot", () -> {
            if (plugins == null) return;
            var chooser = new javafx.stage.DirectoryChooser(); chooser.setTitle(I18n.text("plugins.workspaceRoot"));
            var root = chooser.showDialog(window.getDialogOwner());
            if (root != null) plugins.setWorkspaceRoots(java.util.Map.of("workspace", root.toPath()));
        });
        addButton("plugins.workspaceRevoke", () -> { if (plugins != null) plugins.setWorkspaceRoots(java.util.Map.of()); });
        var reload = new Button(I18n.text("plugins.reload"));
        reload.setOnAction(event -> initialize());
        content.getChildren().add(reload);
        window.addFeatureDisposer(this::close);
        initialize();
    }

    private void addButton(String key, Runnable action) {
        var button = new Button(I18n.text(key));
        button.setOnAction(event -> action.run());
        buttons.getChildren().add(button);
    }

    private void initialize() {
        if (busy || closed) return;
        setBusy(true);
        worker.execute(() -> {
            try {
                var services = PluginPolicyFiles.readServices(PluginPolicyFiles.SYSTEM_POLICY);
                PluginPolicy loaded = services.trust();
                if (registry == null) {
                    Path directory = ApplicationSettings.defaultConfigDirectory(System.getProperty("os.name"),
                            System.getProperty("user.home"), System.getenv("XDG_CONFIG_HOME"), System.getenv("APPDATA"))
                            .resolve("mardexas/plugins");
                    var createdStore = new PluginStore(directory.resolve("packages"));
                    var launcher = SandboxLaunchers.fromInstallation(directory.resolve("runtime"));
                    var created = new PluginRegistry(createdStore, services, launcher, event -> System.getLogger("de.richmarkdown.plugins.audit")
                            .log(System.Logger.Level.INFO, "{0} {1}", event.kind(), event.pluginId()), Duration.ofSeconds(10));
                    synchronized (this) {
                        if (closed) { created.close(); return; }
                        store = createdStore;
                        registry = created;
                    }
                    if (!closed) worker.scheduleWithFixedDelay(this::refreshPolicy, 5, 5, TimeUnit.SECONDS);
                } else registry.updateServicePolicy(services);
                policy = loaded;
                Platform.runLater(() -> {
                    if (closed) { registry.closeAsync(); return; }
                    if (plugins == null) {
                        plugins = EditorPlugins.forWindow(window, registry, loaded.permissions());
                        plugins.setErrorHandler(this::showFailure);
                    }
                    status.setText(I18n.text("plugins.ready"));
                    setBusy(false);
                    refreshList();
                });
            } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException unavailable) {
                revokeOnPolicyFailure();
                Platform.runLater(() -> {
                    if (!closed) {
                        status.setText(I18n.text("plugins.unavailable") + "\n" + PluginPolicyFiles.SYSTEM_POLICY);
                        setBusy(false);
                    }
                });
            }
        });
    }

    private void refreshPolicy() {
        if (closed || registry == null) return;
        try {
            var current = PluginPolicyFiles.readServices(PluginPolicyFiles.SYSTEM_POLICY);
            registry.updateServicePolicy(current);
            policy = current.trust();
        } catch (Exception denied) {
            revokeOnPolicyFailure();
            Platform.runLater(() -> { if (!closed) status.setText(I18n.text("plugins.unavailable")); });
        }
    }

    private void revokeOnPolicyFailure() {
        var current = registry;
        if (current == null || closed) return;
        try { current.updatePolicy(denyAll()); }
        catch (IllegalStateException disposed) { if (!closed) throw disposed; }
    }

    private static PluginPolicy denyAll() {
        return new PluginPolicy(java.util.Map.of(), java.util.Set.of(), java.util.Set.of(), java.util.Set.of());
    }

    private void install() {
        if (busy || registry == null) return;
        var chooser = new FileChooser();
        chooser.setTitle(I18n.text("plugins.install"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Mardexas Plugin", "*.mpx"));
        var selected = chooser.showOpenDialog(window.getDialogOwner());
        if (selected != null) perform(() -> registry.install(selected.toPath()));
    }

    private void selected(java.util.function.Function<String, CompletionStage<?>> action) {
        String row = packages.getSelectionModel().getSelectedItem();
        if (!busy && row != null && plugins != null) perform(() -> action.apply(row.substring(0, row.indexOf('\t'))));
    }

    private void perform(Supplier<CompletionStage<?>> action) {
        setBusy(true);
        try {
            action.get().whenComplete((value, failure) -> Platform.runLater(() -> {
                if (!closed) {
                    if (failure == null) status.setText(I18n.text("plugins.ready"));
                    else showFailure(failure);
                    setBusy(false); refreshList();
                }
            }));
        } catch (RuntimeException failure) { showFailure(failure); setBusy(false); }
    }

    private void showFailure(Throwable failure) {
        if (failure instanceof java.util.concurrent.CompletionException) failure = failure.getCause();
        if (failure instanceof PluginPackages.UnsupportedApiException api) {
            status.setText(java.text.MessageFormat.format(I18n.text("plugins.unsupportedApi"),
                    Integer.toString(api.version()), Integer.toString(api.revision())));
        } else status.setText(I18n.text("plugins.failed"));
    }

    private void refreshList() {
        worker.execute(() -> {
            try {
                var rows = new java.util.ArrayList<String>();
                for (String id : store.installedIds()) {
                    try {
                        var manifest = store.load(id, policy).manifest();
                        rows.add(id + "\t" + manifest.version() + "\t" + manifest.publisher() + "\t" + manifest.permissions());
                    } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException denied) { rows.add(id + "\t" + I18n.text("plugins.denied")); }
                }
                List<String> snapshot = List.copyOf(rows);
                Platform.runLater(() -> { if (!closed) packages.getItems().setAll(snapshot); });
            } catch (java.io.IOException | RuntimeException failure) {
                Platform.runLater(() -> { if (!closed) status.setText(I18n.text("plugins.failed")); });
            }
        });
    }

    private void setBusy(boolean value) { busy = value; buttons.setDisable(value || registry == null); }

    /** Disposes every process and contribution owned by this window. */
    @Override public void close() {
        synchronized (this) {
            if (closed) return;
            closed = true;
        }
        dialog.close();
        if (plugins != null) plugins.close();
        if (registry != null) registry.closeAsync();
        worker.shutdownNow();
        window.getProperties().remove(KEY);
    }
}
