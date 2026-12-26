/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.EditorWindow;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.scene.Cursor;
import javafx.scene.Scene;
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
    private final Button enableButton;
    private final Button disableButton;
    private final Button removeButton;
    private PluginConfigurationDialog configurationDialog;
    private java.util.Set<String> installedIds = java.util.Set.of();
    private java.util.Map<String, de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration> networkDescriptions = java.util.Map.of();
    private java.util.Map<String, PluginManifest> verifiedManifests = java.util.Map.of();
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "plugin-management"); thread.setDaemon(true); return thread;
    });
    private volatile PluginRegistry registry;
    private volatile DesktopPluginTrust.Snapshot snapshot;
    private DesktopPluginTrust trust;
    private PluginStore store;
    private EditorPlugins plugins;
    private volatile boolean closed;
    private volatile boolean busy;
    private boolean restorePending;
    private WaitCursor waitCursor;
    private java.util.Map<String, String> identities = java.util.Map.of();
    private java.util.Set<String> remembered = java.util.Set.of();

    /** Shows the per-window manager without automatically activating packages. */
    public static void show(EditorWindow window) {
        var manager = manager(window);
        if (!manager.busy) {
            if (manager.snapshot == null) manager.initialize();
            else manager.refreshList();
        }
        manager.dialog.show();
    }

    /** Only the desktop startup document opts in. Do not initialize a sandbox for an empty profile. */
    public static void restoreAtStartup(EditorWindow window) {
        try {
            if (window != null && !PluginActivationPreferences.read().isEmpty()) manager(window).restorePending = true;
        } catch (RuntimeException failure) {
            System.getLogger(PluginManager.class.getName()).log(System.Logger.Level.WARNING,
                    "Could not read plugin startup preferences", failure);
        }
    }

    private static PluginManager manager(EditorWindow window) {
        PluginManager manager = (PluginManager) window.getProperties().get(KEY);
        if (manager == null) {
            manager = new PluginManager(window);
            window.getProperties().put(KEY, manager);
        }
        return manager;
    }

    /** Opens the host-owned network configuration for the invoking plugin. */
    public static void configureNetwork(javafx.stage.Window owner, PluginRegistry registry, String id) {
        var description = registry.networkDescription(id);
        var profiles = registry.networkProfiles(id);
        String selected = null;
        if (!profiles.isEmpty()) {
            var choices = new ListView<String>();
            choices.getItems().setAll(profiles.keySet());
            choices.getSelectionModel().selectFirst();
            registry.httpEndpointConfiguration(id).ifPresent(active -> profiles.entrySet().stream()
                    .filter(entry -> entry.getValue().equals(active)).findFirst()
                    .ifPresent(entry -> choices.getSelectionModel().select(entry.getKey())));
            var picker = PluginNetworkDialog.profilePicker(owner, description, choices);
            var use = new ButtonType(I18n.text("menu.open"), ButtonBar.ButtonData.OK_DONE);
            var edit = new ButtonType(I18n.text("menu.edit"));
            var add = new ButtonType(I18n.text("menu.new"));
            var remove = new ButtonType(I18n.text("plugins.http.deleteProfile"));
            picker.getDialogPane().getButtonTypes().setAll(use, edit, add, remove, DialogButtons.CANCEL);
            var result = picker.showAndWait().orElse(DialogButtons.CANCEL);
            selected = choices.getSelectionModel().getSelectedItem();
            if (result == DialogButtons.CANCEL) return;
            if (result == use) {
                registry.activateNetworkProfile(id, selected);
                return;
            }
            if (result == remove) {
                if (selected != null && PluginConfigurationDialog.confirm(owner, id + " — " + selected,
                        "plugins.http.deleteProfile", "plugins.http.deleteProfileConfirm")) {
                    registry.removeNetworkProfile(id, selected);
                }
                return;
            }
            if (result == add) selected = null;
        }
        String editing = selected;
        var current = java.util.Optional.ofNullable(profiles.get(editing == null ? "" : editing));
        var name = PluginNetworkDialog.profileName(owner, selected).showAndWait();
        if (name.isEmpty() || name.get().isBlank()) return;
        String profileName = name.get().strip();
        var configuration = PluginNetworkDialog.create(owner, id,
                current,
                registry.networkManaged(), registry.configuredNetworkEndpoints(id), description,
                (url, key, keep, parameter) -> {
                    registry.configureNamedNetworkProfile(id, editing, profileName, url, key, keep, parameter);
                }, (url, key, keep) -> registry.discoverNetworkParameters(id, editing, url, key, keep));
        configuration.showAndWait();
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
        removeButton = addButton("plugins.remove", () -> selected(id -> {
            if (!PluginConfigurationDialog.confirm(dialog.getDialogPane().getScene().getWindow(), id,
                    "plugins.remove", "plugins.removeConfirm")) return CompletableFuture.completedFuture(null);
            plugins.disable(id);
            return registry.uninstall(id).thenRun(() -> PluginActivationPreferences.forget(id));
        }));
        enableButton = addButton("plugins.enable", () -> {
            String id = selectedId();
            if (!busy && id != null && plugins != null) performActivation(id, () ->
                    PluginActivationPreferences.rememberAfterSuccess(id, identities.get(id), enable(id)));
        });
        disableButton = addButton("plugins.disable", () -> selected(id -> {
            plugins.disable(id);
            PluginActivationPreferences.forget(id);
            return CompletableFuture.completedFuture(null);
        }));
        packages.setOnKeyPressed(event -> {
            if (event.getCode() == javafx.scene.input.KeyCode.ENTER && selectedId() != null) {
                event.consume();
                openConfiguration(selectedId());
            }
        });
        var configure = new MenuItem(I18n.text("plugins.configuration"));
        configure.disableProperty().bind(packages.getSelectionModel().selectedItemProperty().isNull()
                .or(buttons.disableProperty()));
        configure.setOnAction(event -> openConfiguration(selectedId()));
        packages.setContextMenu(new ContextMenu(configure));
        packages.setCellFactory(_ -> new ListCell<>() {
            {
                setOnMouseClicked(event -> {
                    if (!isEmpty() && event.getButton() == javafx.scene.input.MouseButton.PRIMARY
                            && event.getClickCount() == 2) openConfiguration(getItem().split("\t", 2)[0]);
                });
            }
            @Override protected void updateItem(String row, boolean empty) {
                super.updateItem(row, empty);
                if (empty || row == null) {
                    setText(null);
                    return;
                }
                String id = row.substring(0, row.indexOf('\t'));
                boolean enabled = !closed && plugins != null && plugins.isEnabled(id);
                setText(I18n.text(enabled ? "plugins.active" : "plugins.inactive") + "   " + row);
            }
        });
        packages.getSelectionModel().selectedItemProperty().addListener((obs, old, selected) -> updateButtons());
        window.addFeatureDisposer(this::close);
        initialize();
    }

    private Button addButton(String key, Runnable action) {
        var button = new Button(I18n.text(key));
        button.setId(key);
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
            boolean changed = !snapshot.equals(previous);
            Platform.runLater(() -> {
                if (!closed) {
                    if (previous == null && plugins == null) initialize();
                    else {
                        updateButtons();
                        if (changed) {
                            if (configurationDialog != null) configurationDialog.close();
                            refreshList();
                        }
                    }
                }
            });
        } catch (IOException | GeneralSecurityException | RuntimeException denied) {
            snapshot = null;
            Platform.runLater(() -> {
                if (!closed) {
                    if (configurationDialog != null) configurationDialog.close();
                    status.setText(I18n.text("plugins.unavailable"));
                    updateButtons();
                    refreshList();
                }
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
        if (current == null || !current.allowsInstallation()) {
            finishInstallation(new SecurityException("Plugin installation disabled"));
            return;
        }
        if (current.managed()) {
            setBusy(true);
            try {
                registry.install(selected.toPath()).thenAccept(installed -> PluginActivationPreferences.forget(installed.id()))
                        .whenComplete((value, failure) -> finishInstallation(failure));
            } catch (RuntimeException failure) { finishInstallation(failure); }
            return;
        }
        setBusy(true);
        worker.execute(() -> {
            try {
                byte[] archive = PluginStore.readArchive(selected.toPath());
                inspect(archive, null);
            } catch (IOException | RuntimeException failure) { finishInstallation(failure); }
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
        } catch (IOException | GeneralSecurityException | RuntimeException failure) { finishInstallation(failure); }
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
            } catch (IOException | GeneralSecurityException | RuntimeException failure) { finishInstallation(failure); }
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
                registry.install(archive, manifest.id()).thenAccept(installed -> PluginActivationPreferences.forget(installed.id()))
                        .whenComplete((value, failure) -> finishInstallation(failure));
            } catch (IOException | GeneralSecurityException | RuntimeException failure) { finishInstallation(failure); }
        });
    }

    private void openConfiguration(String id) {
        var current = snapshot;
        if (closed || busy || plugins == null || current == null || id == null || configurationDialog != null) return;
        var manifest = verifiedManifests.get(id);
        boolean active = plugins.isEnabled(id);
        var details = new PluginConfigurationDialog(dialog.getDialogPane().getScene().getWindow(), id, manifest, active);
        boolean settings = active && plugins.hasSettings(id);
        boolean network = canConfigureHttp(id, current);
        details.editorOptions(settings, () -> plugins.showSettings(id, details.ownerWindow()), () -> {
                var chooser = new javafx.stage.DirectoryChooser();
                chooser.setTitle(I18n.text("plugins.workspaceRoot"));
                var root = chooser.showDialog(details.ownerWindow());
                if (root != null && details.isShowing() && plugins.isEnabled(id)) {
                    plugins.setWorkspaceRoots(id, java.util.Map.of("workspace", root.toPath()));
                    details.close();
                }
            }, () -> {
                if (plugins.isEnabled(id)) plugins.setWorkspaceRoots(id, java.util.Map.of());
                details.close();
            });
        if (network) {
            var description = networkDescriptions.get(id);
            details.network(description == null ? null : description.title(), () -> perform(() -> {
                if (canConfigureHttp(id, snapshot)) configureNetwork(details.ownerWindow(), registry, id);
                details.close();
                return CompletableFuture.completedFuture(null);
            }), registry.httpEndpointConfiguration(id).isPresent(), () -> {
                details.close();
                perform(() -> {
                    registry.clearHttpEndpoint(id);
                    return CompletableFuture.completedFuture(null);
                });
            });
        }
        if (manifest == null) details.label(I18n.text(installedIds.contains(id) ? "plugins.denied" : "plugins.trust.notInstalled"));
        else details.describeOptions();
        if (!current.managed() && current.grantedIds().contains(id)) {
            details.action("plugins.trust.revoke", () -> {
                if (!PluginConfigurationDialog.confirm(details.ownerWindow(), id,
                        "plugins.trust.revoke", "plugins.trust.revokeConfirm")) return;
                details.close();
                perform(() -> revokeTrust(id));
            });
        }
        configurationDialog = details;
        details.setOnHidden(event -> configurationDialog = null);
        details.show();
    }

    private CompletionStage<?> enable(String id) {
        var current = snapshot;
        if (current == null) return CompletableFuture.failedFuture(new SecurityException("Trust unavailable"));
        if (plugins.isEnabled(id)) return CompletableFuture.completedFuture(null);
        return plugins.enable(id, current.policy(id).permissions());
    }

    private CompletionStage<?> revokeTrust(String id) {
        return CompletableFuture.runAsync(() -> {
            try {
                if (canConfigureHttp(id, snapshot)) registry.clearHttpEndpoint(id);
                trust.revoke(id);
                PluginActivationPreferences.forget(id);
                snapshot = registry.refreshDesktopTrust();
            } catch (IOException | GeneralSecurityException failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, worker);
    }

    private void finish(Throwable failure) {
        finish(failure, false);
    }

    private void finishInstallation(Throwable failure) {
        finish(failure, true);
    }

    private void finish(Throwable failure, boolean installation) {
        Platform.runLater(() -> {
            if (closed) return;
            if (failure == null) status.setText(I18n.text("plugins.ready"));
            else showFailure(failure);
            setBusy(false);
            refreshList();
            if (installation && failure != null && dialog.isShowing()) {
                var alert = new Alert(Alert.AlertType.ERROR);
                alert.initOwner(dialog.getDialogPane().getScene().getWindow());
                alert.setTitle(I18n.text("plugins.install"));
                alert.setHeaderText(null);
                alert.setContentText(status.getText());
                alert.show();
            }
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

    private void performActivation(String id, Supplier<CompletionStage<?>> action) {
        setBusy(true);
        status.setText(id.isBlank() ? I18n.text("plugins.activating") : I18n.text("plugins.activating") + " " + id);
        try {
            action.get().whenComplete((value, failure) ->
                    Platform.runLater(() -> finishActivation(id, failure)));
        } catch (RuntimeException failure) {
            finishActivation(id, failure);
        }
    }

    private void finishActivation(String id, Throwable failure) {
        if (closed) return;
        setBusy(false);
        if (failure == null) status.setText(I18n.text("plugins.ready"));
        else {
            showFailure(failure);
            var alert = activationFailureDialog(id, status.getText(), failure);
            alert.initOwner(dialog.isShowing() ? dialog.getDialogPane().getScene().getWindow() : window.getDialogOwner());
            alert.show();
        }
        refreshList();
    }

    static Alert activationFailureDialog(String id, String summary, Throwable failure) {
        var alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle(I18n.text("plugins.activationFailed"));
        alert.setHeaderText(id.isBlank() ? summary : id + "\n" + summary);
        var trace = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(trace));
        var details = new TextArea(trace.toString());
        details.setEditable(false);
        details.setWrapText(true);
        details.setPrefColumnCount(75);
        details.setPrefRowCount(16);
        alert.getDialogPane().setContent(details);
        alert.setResizable(true);
        return alert;
    }

    private void showFailure(Throwable failure) {
        var current = snapshot;
        System.getLogger(PluginManager.class.getName()).log(System.Logger.Level.WARNING,
                "Plugin action failed", failure);
        status.setText(failureMessage(failure, current != null && current.managed()));
    }

    static String failureMessage(Throwable failure, boolean managed) {
        while (failure instanceof java.util.concurrent.CompletionException && failure.getCause() != null) failure = failure.getCause();
        if (failure instanceof PluginPackages.UnsupportedApiException api) {
            return java.text.MessageFormat.format(I18n.text("plugins.unsupportedApi"),
                    Integer.toString(api.version()), Integer.toString(api.revision()));
        }
        if (failure instanceof PluginPolicy.DeniedException && managed) {
            return I18n.text("plugins.policyDenied") + "\n" + PluginPolicyFiles.SYSTEM_POLICY;
        }
        if (failure instanceof SecurityException || failure instanceof GeneralSecurityException) {
            return I18n.text("plugins.securityDenied");
        }
        return I18n.text("plugins.failed");
    }

    private void refreshList() {
        worker.execute(() -> {
            try {
                var rows = new java.util.ArrayList<String>();
                var fingerprints = new java.util.HashMap<String, String>();
                var saved = PluginActivationPreferences.read();
                var manifests = new java.util.HashMap<String, PluginManifest>();
                var descriptions = new java.util.HashMap<String, de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration>();
                var current = snapshot;
                var installed = store.installedIds();
                var ids = new TreeSet<>(installed);
                if (current != null && !current.managed()) ids.addAll(current.grantedIds());
                for (String id : ids) {
                    if (!installed.contains(id)) { rows.add(id + "\t" + I18n.text("plugins.trust.notInstalled")); continue; }
                    try {
                        if (current == null) throw new SecurityException("Trust unavailable");
                        var effective = current.policy(id);
                        var details = store.loadPackageDetails(id, current);
                        var metadata = details.verified().metadata();
                        var manifest = metadata.authorize(effective, effective.permissions());
                        fingerprints.put(id, PluginActivationPreferences.identity(details.verified().plugin(),
                                effective.publishers().get(manifest.publisher())));
                        manifests.put(id, manifest);
                        if (details.networkConfiguration() != null) descriptions.put(id, details.networkConfiguration());
                        rows.add(id + "\t" + manifest.version() + "\t" + manifest.publisher());
                    } catch (java.io.IOException | java.security.GeneralSecurityException | RuntimeException denied) { rows.add(id + "\t" + I18n.text("plugins.denied")); }
                }
                List<String> listed = List.copyOf(rows);
                var verified = java.util.Map.copyOf(manifests);
                Platform.runLater(() -> {
                    if (closed || !java.util.Objects.equals(current, snapshot)) return;
                    String selected = selectedId();
                    installedIds = java.util.Set.copyOf(installed);
                    verifiedManifests = verified;
                    identities = java.util.Map.copyOf(fingerprints);
                    remembered = saved.keySet();
                    networkDescriptions = java.util.Map.copyOf(descriptions);
                    packages.getItems().setAll(listed);
                    if (selected != null) {
                        listed.stream().filter(row -> row.startsWith(selected + "\t")).findFirst()
                                .ifPresent(packages.getSelectionModel()::select);
                    }
                    updateButtons();
                    if (restorePending && current != null) {
                        restorePending = false;
                        performActivation("", () -> PluginActivationPreferences.restore(identities, this::enable));
                    }
                });
            } catch (java.io.IOException | RuntimeException failure) {
                Platform.runLater(() -> { if (!closed) status.setText(I18n.text("plugins.failed")); });
            }
        });
    }

    private void setBusy(boolean value) {
        if (value && waitCursor == null) {
            waitCursor = new WaitCursor(dialog.getDialogPane(), window.getScene());
        } else if (!value && waitCursor != null) {
            waitCursor.close();
            waitCursor = null;
        }
        busy = value;
        updateButtons();
    }

    /** Preserves inherited and custom cursors on both surfaces of the management operation. */
    static final class WaitCursor implements AutoCloseable {
        private final DialogPane pane;
        private final Scene scene;
        private final Cursor dialogCursor;
        private final Cursor editorCursor;

        WaitCursor(DialogPane pane, Scene scene) {
            this.pane = pane;
            this.scene = scene;
            dialogCursor = pane.getCursor();
            editorCursor = scene == null ? null : scene.getCursor();
            pane.setCursor(Cursor.WAIT);
            if (scene != null) scene.setCursor(Cursor.WAIT);
        }

        @Override public void close() {
            pane.setCursor(dialogCursor);
            if (scene != null) scene.setCursor(editorCursor);
        }
    }

    private String selectedId() {
        String row = packages.getSelectionModel().getSelectedItem();
        return row == null ? null : row.substring(0, row.indexOf('\t'));
    }

    private boolean canConfigureHttp(String id, DesktopPluginTrust.Snapshot current) {
        if (id == null || current == null || !current.grantedIds().contains(id)) return false;
        var manifest = verifiedManifests.get(id);
        return manifest != null && current.policy(id).permissions().contains("net.http.async")
                && PluginNetworkDialog.configurable(manifest.permissions(), current.managed(), current.httpEndpoints(id));
    }

    private void updateButtons() {
        var current = snapshot;
        buttons.setDisable(busy || registry == null || current == null);
        installButton.setDisable(current == null || !current.allowsInstallation());
        String id = selectedId();
        boolean enabled = id != null && plugins != null && plugins.isEnabled(id);
        enableButton.setDisable(id == null || !verifiedManifests.containsKey(id) || enabled);
        disableButton.setDisable(!enabled && (id == null || !remembered.contains(id)));
        packages.refresh();
        removeButton.setDisable(id == null || !installedIds.contains(id));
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
        if (busy) setBusy(false);
        if (configurationDialog != null) configurationDialog.close();
        dialog.close();
        if (plugins != null) plugins.close();
        if (registry != null) registry.closeAsync();
        worker.shutdownNow();
        window.getProperties().remove(KEY);
    }
}
