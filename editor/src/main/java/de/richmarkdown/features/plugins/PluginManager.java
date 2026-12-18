/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.scene.control.*;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.FileChooser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.util.HexFormat;
import java.util.TreeSet;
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
    private final Label trustMode = new Label();
    private final FlowPane buttons = new FlowPane(8, 8);
    private final Button installButton;
    private final Button revokeButton;
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "plugin-management"); thread.setDaemon(true); return thread;
    });
    private volatile PluginRegistry registry;
    private volatile DesktopPluginTrust.Snapshot snapshot;
    private DesktopPluginTrust trust;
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
        trustMode.setWrapText(true);
        var content = new VBox(10, trustMode, packages, buttons, status);
        content.setPrefSize(720, 400);
        VBox.setVgrow(packages, Priority.ALWAYS);
        dialog.getDialogPane().setContent(content);
        installButton = addButton("plugins.install", this::install);
        revokeButton = addButton("plugins.trust.revoke", () -> selected(this::revokeTrust));
        packages.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> updateButtons());
        addButton("plugins.enable", () -> selected(this::enable));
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

    private Button addButton(String key, Runnable action) {
        var button = new Button(I18n.text(key));
        button.setOnAction(event -> action.run());
        buttons.getChildren().add(button);
        return button;
    }

    private void initialize() {
        if (busy || closed) return;
        setBusy(true);
        worker.execute(() -> {
            try {
                if (registry == null) {
                    Path directory = ApplicationSettings.defaultConfigDirectory(System.getProperty("os.name"),
                            System.getProperty("user.home"), System.getenv("XDG_CONFIG_HOME"), System.getenv("APPDATA"))
                            .resolve("mardexas/plugins");
                    var createdTrust = new DesktopPluginTrust(directory);
                    var createdStore = new PluginStore(directory.resolve("packages"));
                    var launcher = SandboxLaunchers.fromInstallation(directory.resolve("runtime"));
                    var created = new PluginRegistry(createdStore, createdTrust, launcher, event -> System.getLogger("de.richmarkdown.plugins.audit")
                            .log(System.Logger.Level.INFO, "{0} {1}", event.kind(), event.pluginId()), Duration.ofSeconds(10));
                    synchronized (this) {
                        if (closed) { created.close(); return; }
                        trust = createdTrust;
                        store = createdStore;
                        registry = created;
                    }
                    if (!closed) worker.scheduleWithFixedDelay(this::refreshPolicy, 5, 5, TimeUnit.SECONDS);
                }
                snapshot = registry.refreshDesktopTrust();
                Platform.runLater(() -> {
                    if (closed) { registry.closeAsync(); return; }
                    if (plugins == null) {
                        plugins = EditorPlugins.forWindow(window, registry, PluginManifest.supportedPermissions(2));
                        plugins.setErrorHandler(this::showFailure);
                    }
                    status.setText(I18n.text("plugins.ready"));
                    setBusy(false);
                    refreshList();
                });
            } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException unavailable) {
                snapshot = null;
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
            var previous = snapshot;
            snapshot = registry.refreshDesktopTrust();
            if (!snapshot.equals(previous)) Platform.runLater(() -> {
                if (!closed) {
                    if (previous == null && plugins == null) initialize();
                    else { updateButtons(); refreshList(); }
                }
            });
        } catch (IOException | GeneralSecurityException | RuntimeException denied) {
            snapshot = null;
            Platform.runLater(() -> {
                if (!closed) { status.setText(I18n.text("plugins.unavailable")); updateButtons(); refreshList(); }
            });
        }
    }

    private void install() {
        var current = snapshot;
        if (busy || current == null || !current.allowsInstallation()) return;
        var chooser = new FileChooser();
        chooser.setTitle(I18n.text("plugins.install"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Mardexas Plugin", "*.mpx"));
        var selected = chooser.showOpenDialog(window.getDialogOwner());
        if (selected == null) return;
        current = snapshot;
        if (current == null || !current.allowsInstallation()) return;
        if (current.managed()) {
            perform(() -> registry.install(selected.toPath()));
            return;
        }
        setBusy(true);
        worker.execute(() -> {
            try {
                byte[] archive = PluginStore.readArchive(selected.toPath());
                inspect(archive, null);
            } catch (IOException | RuntimeException failure) { finish(failure); }
        });
    }

    private void inspect(byte[] archive, PublicKey candidate) {
        try {
            var inspection = PluginPackages.inspect(archive, candidate);
            String fingerprint = HexFormat.ofDelimiter(":").withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(inspection.publisherKey().getEncoded()));
            Platform.runLater(() -> confirmTrust(archive, inspection, fingerprint));
        } catch (PluginPackages.MissingPublisherKeyException missing) {
            Platform.runLater(() -> choosePublisherKey(archive));
        } catch (IOException | GeneralSecurityException | RuntimeException failure) { finish(failure); }
    }

    private void choosePublisherKey(byte[] archive) {
        if (closed) return;
        if (!dialog.isShowing()) { setBusy(false); return; }
        var chooser = new FileChooser();
        chooser.setTitle(I18n.text("plugins.trust.keyFile"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Ed25519 X.509 (*.der)", "*.der"));
        var file = chooser.showOpenDialog(window.getDialogOwner());
        if (file == null) { setBusy(false); return; }
        worker.execute(() -> {
            try {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid publisher key file");
                try (var input = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    inspect(archive, PluginPackages.readPublisherKey(input.readNBytes(4097)));
                }
            } catch (IOException | GeneralSecurityException | RuntimeException failure) { finish(failure); }
        });
    }

    private void confirmTrust(byte[] archive, PluginPackages.Inspection inspection, String fingerprint) {
        if (closed) return;
        if (!dialog.isShowing()) { setBusy(false); return; }
        var manifest = inspection.metadata().manifest();
        var consent = PluginTrustDialog.create(dialog.getDialogPane().getScene().getWindow(), inspection, fingerprint);
        var selection = consent.showAndWait();
        if (closed) return;
        if (selection.isEmpty()) { setBusy(false); return; }
        worker.execute(() -> {
            try {
                trust.approve(archive, inspection.publisherKey(), selection.get());
                snapshot = registry.refreshDesktopTrust();
                registry.install(archive, manifest.id()).whenComplete((value, failure) -> finish(failure));
            } catch (IOException | GeneralSecurityException | RuntimeException failure) { finish(failure); }
        });
    }

    private CompletionStage<?> enable(String id) {
        var current = snapshot;
        if (current == null) return CompletableFuture.failedFuture(new SecurityException("Trust unavailable"));
        return plugins.enable(id, current.policy(id).permissions());
    }

    private CompletionStage<?> revokeTrust(String id) {
        return CompletableFuture.runAsync(() -> {
            try {
                trust.revoke(id);
                snapshot = registry.refreshDesktopTrust();
            } catch (IOException | GeneralSecurityException failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, worker);
    }

    private void finish(Throwable failure) {
        Platform.runLater(() -> {
            if (closed) return;
            if (failure == null) status.setText(I18n.text("plugins.ready"));
            else showFailure(failure);
            setBusy(false);
            refreshList();
        });
    }

    private void selected(java.util.function.Function<String, CompletionStage<?>> action) {
        String row = packages.getSelectionModel().getSelectedItem();
        if (!busy && row != null && plugins != null) perform(() -> action.apply(row.substring(0, row.indexOf('\t'))));
    }

    private void perform(Supplier<CompletionStage<?>> action) {
        setBusy(true);
        try {
            action.get().whenComplete((value, failure) -> finish(failure));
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
                var current = snapshot;
                var installed = store.installedIds();
                var ids = new TreeSet<>(installed);
                if (current != null && !current.managed()) ids.addAll(current.grantedIds());
                for (String id : ids) {
                    if (!installed.contains(id)) { rows.add(id + "\t" + I18n.text("plugins.trust.notInstalled")); continue; }
                    try {
                        if (current == null) throw new SecurityException("Trust unavailable");
                        var effective = current.policy(id);
                        var metadata = store.loadPackage(id, current).metadata();
                        var manifest = metadata.authorize(effective, effective.permissions());
                        rows.add(id + "\t" + manifest.version() + "\t" + manifest.publisher() + "\t" + new TreeSet<>(manifest.permissions()));
                    } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException denied) { rows.add(id + "\t" + I18n.text("plugins.denied")); }
                }
                List<String> snapshot = List.copyOf(rows);
                Platform.runLater(() -> { if (!closed) packages.getItems().setAll(snapshot); });
            } catch (java.io.IOException | RuntimeException failure) {
                Platform.runLater(() -> { if (!closed) status.setText(I18n.text("plugins.failed")); });
            }
        });
    }

    private void setBusy(boolean value) { busy = value; updateButtons(); }

    private void updateButtons() {
        var current = snapshot;
        buttons.setDisable(busy || registry == null || current == null);
        installButton.setDisable(current == null || !current.allowsInstallation());
        String row = packages.getSelectionModel().getSelectedItem();
        revokeButton.setDisable(current == null || current.managed() || row == null
                || !current.grantedIds().contains(row.substring(0, row.indexOf('\t'))));
        String mode = current == null ? "plugins.trust.unavailable" : current.managed()
                ? "plugins.trust.managed" : "plugins.trust.personal";
        String message = I18n.text(mode);
        if (current != null && current.managed() && !current.allowsInstallation()) {
            message += " " + I18n.text("plugins.trust.installBlocked");
        }
        trustMode.setText(message);
    }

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
