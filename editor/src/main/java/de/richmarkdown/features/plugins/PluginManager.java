/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.ui.AccessibilityOptions;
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
    private final Environment environment;
    private final de.richmarkdown.ui.WorkspaceWindow workspace;
    private final java.util.Map<EditorWindow, EditorPlugins> documents = new java.util.LinkedHashMap<>();
    private final java.util.Set<String> enabledIds = new java.util.LinkedHashSet<>();
    private final java.util.Map<String, String> panelTitles = new java.util.LinkedHashMap<>();
    private String selectedPanel;
    private boolean switching;
    private final javafx.animation.Timeline refreshPanels = new javafx.animation.Timeline(
            new javafx.animation.KeyFrame(javafx.util.Duration.millis(500), _ -> updateDock()));
    private final javafx.collections.ListChangeListener<EditorWindow> membership = change -> {
        while (change.next()) {
            for (var removed : change.getRemoved()) {
                var old = documents.remove(removed);
                if (old != null) old.close();
            }
            for (var added : change.getAddedSubList()) attach(added);
        }
        updateDock();
    };
    private final javafx.beans.value.ChangeListener<EditorWindow> targetChanged = (_, _, _) -> updateDock();
    private final Dialog<Void> dialog = new Dialog<>();
    private final ListView<String> packages = new ListView<>();
    private final Label status = new Label();
    private final Label trustMode = new Label();
    private final FlowPane buttons = new FlowPane(8, 8);
    private final Button installButton;
    private final Button githubButton;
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
    private java.util.Map<String, java.util.Set<String>> optionalPermissions = java.util.Map.of();
    private volatile DesktopPluginTrust.Snapshot snapshot;
    private volatile DesktopPluginTrust trust;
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
        return manager(window, new Environment());
    }

    /** Desktop resources are scoped to a single manager and its profile. */
    static class Environment {
        Path profile() {
            return ApplicationSettings.defaultConfigDirectory(System.getProperty("os.name"),
                    System.getProperty("user.home"), System.getenv("XDG_CONFIG_HOME"), System.getenv("APPDATA"))
                    .resolve("mardexas/plugins");
        }

        SandboxLauncher launcher(Path runtime) throws IOException {
            return SandboxLaunchers.fromInstallation(runtime);
        }

        DesktopPluginTrust trust(Path profile) throws IOException {
            return new DesktopPluginTrust(profile);
        }

        java.io.File chooseFile(FileChooser chooser, javafx.stage.Window owner) {
            return chooser.showOpenDialog(owner);
        }

        java.io.File chooseDirectory(javafx.stage.DirectoryChooser chooser, javafx.stage.Window owner) {
            return chooser.showDialog(owner);
        }

        List<GitHubCatalog.Entry> list(GitHubCatalog catalog)
                throws IOException, GeneralSecurityException, InterruptedException {
            return catalog.list();
        }

        byte[] download(GitHubCatalog catalog, GitHubCatalog.Entry entry)
                throws IOException, GeneralSecurityException, InterruptedException {
            return catalog.download(entry);
        }
    }

    static PluginManager manager(EditorWindow window, Environment environment) {
        var owner = window.getDialogOwner();
        PluginManager manager = (PluginManager) owner.getProperties().get(KEY);
        if (manager == null) {
            manager = new PluginManager(window, environment);
            owner.getProperties().put(KEY, manager);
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

    private PluginManager(EditorWindow window, Environment environment) {
        this.window = window;
        this.environment = environment;
        workspace = window.getWorkspace();
        dialog.initOwner(window.getDialogOwner());
        AccessibilityOptions.applyDialogFont(dialog);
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
        githubButton = addButton("plugins.github", this::catalog);
        removeButton = addButton("plugins.remove", () -> selected(id -> {
            if (!PluginConfigurationDialog.confirm(dialog.getDialogPane().getScene().getWindow(), id,
                    "plugins.remove", "plugins.removeConfirm")) return CompletableFuture.completedFuture(null);
            disable(id);
            return registry.uninstall(id).thenRun(() -> PluginActivationPreferences.forget(id));
        }));
        enableButton = addButton("plugins.enable", () -> {
            String id = selectedId();
            if (!busy && id != null && plugins != null) performActivation(id, () ->
                    PluginActivationPreferences.rememberAfterSuccess(id, identities.get(id), enable(id)));
        });
        disableButton = addButton("plugins.disable", () -> selected(id -> {
            disable(id);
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
        if (workspace == null) window.addFeatureDisposer(this::close);
        else workspace.addEventHandler(javafx.stage.WindowEvent.WINDOW_HIDDEN, _ -> close());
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
                    Path directory = environment.profile();
                    var createdTrust = environment.trust(directory);
                    var createdStore = new PluginStore(directory.resolve("packages"));
                    var launcher = environment.launcher(directory.resolve("runtime"));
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
                    if (documents.isEmpty()) {
                        if (workspace == null) attach(window);
                        else {
                            workspace.pluginDocuments().addListener(membership);
                            workspace.pluginTargetProperty().addListener(targetChanged);
                            workspace.pluginDocuments().forEach(this::attach);
                            refreshPanels.setCycleCount(javafx.animation.Animation.INDEFINITE);
                            refreshPanels.play();
                            updateDock();
                        }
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

    private void attach(EditorWindow document) {
        var registration = EditorPlugins.forWindow(document, registry, PluginManifest.supportedPermissions(2), workspace != null);
        registration.setErrorHandler(this::showFailure);
        documents.put(document, registration);
        if (workspace == null) plugins = registration;
        else registration.onDockChange(() -> {
            if (switching || closed) return;
            if (registration == plugins && registration.dockSelection() != null) selectedPanel = registration.dockSelection();
            updateDock();
        });
        if (snapshot == null) return;
        for (String id : enabledIds) {
            registration.enable(id, snapshot.policy(id).permissions()).whenComplete((_, failure) -> {
                if (failure != null) Platform.runLater(() -> {
                    if (!closed && documents.get(document) == registration) showFailure(failure);
                });
            });
        }
    }

    private void updateDock() {
        if (workspace == null || switching || closed) return;
        switching = true;
        try {
            var next = documents.get(workspace.pluginTargetProperty().get());
            if (plugins != next && plugins != null && documents.containsValue(plugins)) {
                plugins.mountDock(false, null, java.util.Map.of());
            }
            plugins = next;
            if (plugins == null) return;
            documents.values().forEach(registration -> panelTitles.putAll(registration.dockTitles()));
            panelTitles.keySet().removeIf(id -> documents.values().stream().noneMatch(registration -> registration.isEnabled(id)));
            if (selectedPanel == null || !panelTitles.containsKey(selectedPanel)) {
                selectedPanel = panelTitles.keySet().stream().findFirst().orElse(null);
            }
            plugins.mountDock(true, selectedPanel, panelTitles);
            if (selectedPanel != null) plugins.requestPanel(selectedPanel);
        } finally {
            switching = false;
        }
    }

    private void disable(String id) {
        enabledIds.remove(id);
        panelTitles.remove(id);
        documents.values().forEach(registration -> registration.disable(id));
        updateDock();
    }

    private void refreshPolicy() {
        if (closed || registry == null) return;
        try {
            var previous = snapshot;
            snapshot = registry.refreshDesktopTrust();
            boolean changed = !snapshot.equals(previous);
            Platform.runLater(() -> {
                if (!closed) {
                    enabledIds.removeIf(id -> documents.values().stream().noneMatch(registration -> registration.hasRegistration(id)));
                    if (previous == null && documents.isEmpty()) initialize();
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

    private void catalog() {
        if (busy || snapshot == null || !snapshot.allowsGitHub()) return;
        setBusy(true);
        var source = new GitHubCatalog(registry);
        worker.execute(() -> {
            try {
                var entries = environment.list(source);
                Platform.runLater(() -> selectPackage(source, entries));
            } catch (Exception failure) {
                finishInstallation(new IOException(I18n.text("plugins.github.error"), failure));
            }
        });
    }

    private void selectPackage(GitHubCatalog source, List<GitHubCatalog.Entry> entries) {
        if (closed || !dialog.isShowing() || entries.isEmpty()) {
            setBusy(false);
            return;
        }
        var choices = new java.util.LinkedHashMap<String, GitHubCatalog.Entry>();
        for (var entry : entries) {
            var installed = verifiedManifests.get(entry.id());
            String previous = installed == null ? "–" : installed.version();
            choices.put(entry.name() + "   " + previous + " → " + entry.version(), entry);
        }
        var picker = new javafx.scene.control.ChoiceDialog<>(choices.keySet().iterator().next(), choices.keySet());
        picker.initOwner(dialog.getDialogPane().getScene().getWindow());
        picker.setTitle(I18n.text("plugins.github"));
        picker.setHeaderText(I18n.text("plugins.github.choose"));
        picker.setContentText("GitHub");
        picker.getDialogPane().getButtonTypes().setAll(DialogButtons.OK, DialogButtons.CANCEL);
        var selected = picker.showAndWait().map(choices::get);
        if (selected.isEmpty() || closed) {
            setBusy(false);
            return;
        }
        var entry = selected.get();
        var current = verifiedManifests.get(entry.id());
        boolean available = entry.compatible() && (current == null || newer(entry.version(), current.version()));
        var confirm = new Alert(Alert.AlertType.CONFIRMATION);
        confirm.initOwner(dialog.getDialogPane().getScene().getWindow());
        confirm.setHeaderText(entry.name() + " " + entry.version() + " · mardexas");
        confirm.setContentText(entry.description() + "\n\n" + entry.permissions() + "\nAPI 2 / " + entry.revision());
        var action = new ButtonType(I18n.text(current == null ? "plugins.install" : "plugins.github.update"));
        confirm.getButtonTypes().setAll(DialogButtons.CANCEL, action);
        var cancel = (Button) confirm.getDialogPane().lookupButton(DialogButtons.CANCEL);
        cancel.setDefaultButton(true);
        confirm.setOnShown(event -> cancel.requestFocus());
        confirm.getDialogPane().lookupButton(action).setDisable(!available);
        if (!available) confirm.setContentText(confirm.getContentText() + "\n" + I18n.text("plugins.github.unavailable"));
        if (confirm.showAndWait().orElse(null) != action || closed) {
            setBusy(false);
            return;
        }
        worker.execute(() -> {
            try {
                var bytes = environment.download(source, entry);
                snapshot = registry.refreshDesktopTrust();
                if (!snapshot.allowsGitHub()) throw new SecurityException("GitHub disabled");
                if (snapshot.managed()) installOnline(bytes, entry.id());
                else inspect(bytes, null, true);
            } catch (Exception failure) { finishInstallation(failure); }
        });
    }

    static boolean newer(String version, String installed) {
        if (!installed.matches("[0-9]+[.][0-9]+[.][0-9]+")) return false;
        var latest = version.split("[.]");
        var previous = installed.split("[.]");
        for (int index = 0; index < latest.length; index++) {
            int order = new java.math.BigInteger(latest[index]).compareTo(new java.math.BigInteger(previous[index]));
            if (order != 0) return order > 0;
        }
        return false;
    }

    private void installOnline(byte[] archive, String id) {
        registry.installGitHub(archive, id).thenAccept(installed -> PluginActivationPreferences.forget(installed.id()))
                .whenComplete((value, failure) -> finishInstallation(failure));
    }

    private void install() {
        var current = snapshot;
        if (busy || current == null || !current.allowsInstallation()) return;
        var chooser = new FileChooser();
        chooser.setTitle(I18n.text("plugins.install"));
        chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Mardexas Plugin", "*.mpx"));
        var selected = environment.chooseFile(chooser, window.getDialogOwner());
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
                inspect(archive, null, false);
            } catch (IOException | RuntimeException failure) { finishInstallation(failure); }
        });
    }

    private void inspect(byte[] archive, PublicKey candidate, boolean online) {
        try {
            var inspection = PluginPackages.inspect(archive, candidate);
            String fingerprint = HexFormat.ofDelimiter(":").withUpperCase().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(inspection.publisherKey().getEncoded()));
            Platform.runLater(() -> confirmTrust(archive, inspection, fingerprint, online));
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
        var file = environment.chooseFile(chooser, window.getDialogOwner());
        if (file == null) { setBusy(false); return; }
        worker.execute(() -> {
            try {
                if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) throw new IOException("Invalid publisher key file");
                try (var input = Files.newInputStream(file.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                    inspect(archive, PluginPackages.readPublisherKey(input.readNBytes(4097)), false);
                }
            } catch (IOException | GeneralSecurityException | RuntimeException failure) { finishInstallation(failure); }
        });
    }

    private void confirmTrust(byte[] archive, PluginPackages.Inspection inspection, String fingerprint, boolean online) {
        if (closed) return;
        if (!dialog.isShowing()) { setBusy(false); return; }
        var manifest = inspection.metadata().manifest();
        var consent = PluginTrustDialog.create(dialog.getDialogPane().getScene().getWindow(), inspection, fingerprint);
        var selection = consent.showAndWait();
        if (closed) return;
        if (selection.isEmpty()) { setBusy(false); return; }
        worker.execute(() -> {
            try {
                registry.installApproved(archive, manifest.id(), inspection.publisherKey(), selection.get(), online)
                        .thenAccept(installed -> {
                            PluginActivationPreferences.forget(installed.id());
                            // The approval changed the registry's trust snapshot. Publish the same grant
                            // before refreshing the list so the newly installed plugin is usable immediately.
                            try {
                                snapshot = registry.refreshDesktopTrust();
                            } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                                snapshot = null;
                                throw new java.util.concurrent.CompletionException(failure);
                            }
                        })
                        .whenComplete((value, failure) -> finishInstallation(failure));
            } catch (RuntimeException failure) { finishInstallation(failure); }
        });
    }

    private void openConfiguration(String id) {
        var current = snapshot;
        if (closed || busy || plugins == null || current == null || id == null || configurationDialog != null) return;
        var manifest = verifiedManifests.get(id);
        boolean active = plugins.isEnabled(id);
        var details = new PluginConfigurationDialog(dialog.getDialogPane().getScene().getWindow(), id, manifest, active);
        var optional = optionalPermissions.getOrDefault(id, java.util.Set.of());
        if (manifest != null && !current.managed() && !optional.isEmpty()) {
            details.permissions(optional, manifest.permissions(), selected -> {
                if (!PluginConfigurationDialog.confirm(details.ownerWindow(), id,
                        "plugins.permissions.apply", "plugins.permissions.confirm")) return;
                details.close();
                changePermissions(id, current, selected, active);
            });
        }
        boolean settings = active && plugins.hasSettings(id);
        boolean network = canConfigureHttp(id, current);
        details.editorOptions(settings, () -> plugins.showSettings(id, details.ownerWindow()), () -> {
                var chooser = new javafx.stage.DirectoryChooser();
                chooser.setTitle(I18n.text("plugins.workspaceRoot"));
                var root = environment.chooseDirectory(chooser, details.ownerWindow());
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

    private void changePermissions(String id, DesktopPluginTrust.Snapshot expected, java.util.Set<String> selected,
                                   boolean active) {
        setBusy(true);
        var title = panelTitles.get(id);
        boolean selectedBefore = id.equals(selectedPanel);
        worker.execute(() -> {
            try {
                var cleanup = registry.changePermissions(id, expected, selected);
                snapshot = registry.refreshDesktopTrust();
                cleanup.whenComplete((_, failure) -> Platform.runLater(() -> {
                    if (closed) return;
                    disable(id);
                    if (failure != null || !active) finish(failure);
                    else {
                        performActivation(id, () -> enable(id).thenRun(() -> {
                            if (closed || title == null) return;
                            panelTitles.put(id, title);
                            if (selectedBefore) selectedPanel = id;
                            updateDock();
                        }));
                    }
                }));
            } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                finish(failure);
            }
        });
    }

    private CompletionStage<?> enable(String id) {
        var current = snapshot;
        if (current == null) return CompletableFuture.failedFuture(new SecurityException("Trust unavailable"));
        if (enabledIds.contains(id)) return CompletableFuture.completedFuture(null);
        enabledIds.add(id);
        // One workspace can exceed the broker's bounded admission queue.
        CompletionStage<Void> pending = CompletableFuture.completedFuture(null);
        for (var registration : java.util.List.copyOf(documents.values())) {
            pending = pending.thenCompose(_ -> {
                if (closed || !enabledIds.contains(id) || !documents.containsValue(registration)) {
                    return CompletableFuture.completedFuture(null);
                }
                return registration.enable(id, current.policy(id).permissions()).handle((_, failure) -> {
                    if (failure != null && !closed && documents.containsValue(registration)) {
                        throw new java.util.concurrent.CompletionException(failure);
                    }
                    return null;
                });
            });
        }
        return pending.whenComplete((_, failure) -> {
            if (failure != null && !closed) disable(id);
            updateDock();
        });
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
                AccessibilityOptions.applyDialogFont(alert);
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
        AccessibilityOptions.applyDialogFont(alert);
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
                var optional = new java.util.HashMap<String, java.util.Set<String>>();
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
                        optional.put(id, metadata.optionalPermissions());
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
                    optionalPermissions = java.util.Map.copyOf(optional);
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
            waitCursor = new WaitCursor(dialog.getDialogPane(), window.getDialogOwner().getScene());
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
        githubButton.setDisable(current == null || !current.allowsGitHub());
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
        if (current != null && current.allowsInstallation() && !current.allowsGitHub()) {
            message += " " + I18n.text("plugins.github.blocked");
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
        refreshPanels.stop();
        if (workspace != null) {
            workspace.pluginDocuments().removeListener(membership);
            workspace.pluginTargetProperty().removeListener(targetChanged);
        }
        documents.values().forEach(EditorPlugins::close);
        documents.clear();
        if (registry != null) registry.closeAsync();
        worker.shutdownNow();
        window.getDialogOwner().getProperties().remove(KEY);
    }
}
