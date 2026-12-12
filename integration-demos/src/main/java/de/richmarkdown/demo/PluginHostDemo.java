/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.api.EditorPane;
import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.runtime.SandboxLaunchers;
import de.richmarkdown.plugins.runtime.PluginPolicyFiles;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import de.richmarkdown.plugins.runtime.PluginStore;
import de.richmarkdown.ui.EditorWindow;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.MenuBar;
import javafx.scene.control.SplitPane;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

/** Executable trusted-host example sharing one registry across three editor compositions. */
public final class PluginHostDemo extends Application {
    private final ScheduledExecutorService worker = Executors.newSingleThreadScheduledExecutor();
    private final Label status = new Label("Preparing plugin host…");
    private volatile PluginRegistry registry;
    private volatile boolean stopped;
    private Hosts hosts;

    @Override public void start(Stage stage) {
        stage.setTitle("Mardexas plugin hosts");
        stage.setScene(new Scene(new BorderPane(status), 1100, 700));
        stage.show();
        var options = getParameters().getNamed();
        String store = options.get("store"), plugin = options.get("plugin");
        if (store == null || plugin == null) {
            status.setText("Supply --store=/path/to/installed/packages and --plugin=publisher.plugin");
            return;
        }
        Set<String> consent = Set.copyOf(List.of(options.getOrDefault("permissions",
                "commands,document.read,preview.render").split(",")));
        if (!de.richmarkdown.plugins.PluginManifest.supportedPermissions(2).containsAll(consent)) {
            status.setText("Unknown host permission in --permissions.");
            return;
        }
        worker.execute(() -> {
            try {
                var policy = PluginPolicyFiles.readServices(PluginPolicyFiles.SYSTEM_POLICY);
                var packages = new PluginStore(Path.of(store));
                var launcher = SandboxLaunchers.fromInstallation(Path.of(store).resolveSibling("demo-runtime"));
                var created = new PluginRegistry(packages, policy, launcher, event -> { }, Duration.ofSeconds(10));
                registry = created;
                if (stopped) { created.close(); return; }
                Platform.runLater(() -> {
                    if (stopped) return;
                    hosts = new Hosts(stage, created, consent, true);
                    if (options.containsKey("workspace")) hosts.registrations.getLast().setWorkspaceRoots(Map.of("workspace", Path.of(options.get("workspace"))));
                    hosts.registrations.forEach(registration -> registration.setErrorHandler(failure ->
                            hosts.status.setText("Plugin operation failed; the host remains available.")));
                    hosts.enable(plugin);
                });
                worker.scheduleWithFixedDelay(() -> refreshPolicy(created), 5, 5, TimeUnit.SECONDS);
            } catch (Exception unavailable) {
                Platform.runLater(() -> status.setText("Plugin host unavailable. Check Linux isolation and administrator policy."));
            }
        });
    }

    private void refreshPolicy(PluginRegistry current) {
        if (stopped) return;
        try { current.updateServicePolicy(PluginPolicyFiles.readServices(PluginPolicyFiles.SYSTEM_POLICY)); }
        catch (Exception unavailable) { current.updatePolicy(new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of())); }
    }

    @Override public void stop() {
        stopped = true;
        if (hosts != null) hosts.close();
        worker.execute(() -> { if (registry != null) registry.close(); });
        worker.shutdown();
    }

    /** The caller owns the registry and primary stage; closing these hosts revokes only their documents. */
    static final class Hosts implements AutoCloseable {
        final MarkdownEditor bare = new MarkdownEditor();
        final EditorPane pane = new EditorPane(EditorPane.Presentation.RIBBON);
        final EditorWindow window;
        final de.richmarkdown.ui.WorkspaceWindow workspace;
        final Label status = new Label("Enable the selected plugin in each host.");
        final List<EditorPlugins> registrations;
        private boolean closed;
        private boolean embeddedClosed;

        Hosts(Stage stage, PluginRegistry registry, Set<String> consent) { this(stage, registry, consent, false); }
        Hosts(Stage stage, PluginRegistry registry, Set<String> consent, boolean withWorkspace) {
            workspace = withWorkspace ? new de.richmarkdown.ui.WorkspaceWindow() : null;
            window = workspace == null ? new EditorWindow() : workspace.activeDocument() == null ? workspace.newDocument() : workspace.activeDocument();
            var barePlugins = new EditorPlugins(bare, registry, consent);
            var readOnlyConsent = new java.util.HashSet<>(consent);
            readOnlyConsent.removeIf(permission -> permission.startsWith("document.") && !permission.equals("document.read"));
            pane.setReadOnly(true);
            var panePlugins = new EditorPlugins(pane, registry, readOnlyConsent);
            var windowPlugins = EditorPlugins.forWindow(window, registry, consent);
            registrations = List.of(barePlugins, panePlugins, windowPlugins);
            var editorRow = new HBox(barePlugins.getDiagnosticGutter(), bare.getControl());
            HBox.setHgrow(bare.getControl(), Priority.ALWAYS);
            var bareRoot = new BorderPane(editorRow,
                    new VBox(new MenuBar(barePlugins.getMenu()), barePlugins.getToolBar()),
                    barePlugins.getSidePanel(), null, null);
            bare.getControl().setContextMenu(barePlugins.getContextMenu());
            stage.setScene(new Scene(new BorderPane(new SplitPane(bareRoot, pane), null, null, status, null), 1100, 700));
            stage.setOnHidden(event -> closeEmbedded());
            window.setTitle("Mardexas plugin host — independent window");
            if (workspace == null) window.show(); else workspace.show();
        }

        java.util.concurrent.CompletionStage<List<PluginRegistry.Handle>> enable(String id) {
            // Sequence activation because all registrations intentionally share one runner.
            var handles = new java.util.ArrayList<PluginRegistry.Handle>();
            java.util.concurrent.CompletionStage<Void> enabled = java.util.concurrent.CompletableFuture.completedFuture(null);
            for (var registration : registrations) enabled = enabled.thenCompose(ignored -> registration.enable(id).thenAccept(handles::add));
            enabled.whenComplete((ignored, failure) -> Platform.runLater(() -> {
                if (!closed) status.setText(failure == null ? "Plugin enabled; the Ribbon pane is read-only."
                        : "Plugin activation failed. Check installation, policy and host grants.");
            }));
            return enabled.thenApply(ignored -> List.copyOf(handles));
        }

        @Override public void close() {
            if (closed) return;
            closed = true;
            closeEmbedded();
            registrations.getLast().close();
            if (workspace == null) { window.disposeFeatures(); window.hide(); }
            else { workspace.dispose(); workspace.hide(); }
        }

        private void closeEmbedded() {
            if (embeddedClosed) return;
            embeddedClosed = true;
            registrations.getFirst().close();
            registrations.get(1).close();
            bare.getControl().setContextMenu(null);
            bare.getControl().setSkin(null);
            pane.close();
        }
    }

    public static void main(String[] args) { launch(args); }
}
