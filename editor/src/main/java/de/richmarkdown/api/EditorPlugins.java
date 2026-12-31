/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.runtime.PluginRegistry;
import de.richmarkdown.ui.EditorWindow;
import javafx.application.Platform;
import javafx.scene.control.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

/** Explicit host consent and disposable contributions for an editor. All public operations run on FX. */
public final class EditorPlugins implements AutoCloseable {
    private final MarkdownEditor editor;
    private final PluginRegistry registry;
    private java.util.Map<String,java.nio.file.Path> workspaceRoots = java.util.Map.of();
    /** Explicit host consent. Replacing roots immediately revokes outstanding file operations. FX thread only. */
    public void setWorkspaceRoots(java.util.Map<String,java.nio.file.Path> roots) {
        if (!Platform.isFxApplicationThread()) throw new IllegalStateException("FX thread required");
        if (closed) throw new IllegalStateException("Plugin host closed");
        workspaceRoots = checkedRoots(roots);
        for (var binding : bindings.values()) binding.session.setWorkspace(window, workspaceRoots);
    }

    /** Replaces roots for one active registration only. The grant ends with that registration. */
    public void setWorkspaceRoots(String pluginId, Map<String, java.nio.file.Path> roots) {
        if (!isEnabled(pluginId)) throw new IllegalStateException("Plugin not active");
        bindings.get(pluginId).session.setWorkspace(window, checkedRoots(roots));
    }

    private static Map<String, java.nio.file.Path> checkedRoots(Map<String, java.nio.file.Path> roots) {
        if (roots.size() > 16) throw new IllegalArgumentException("Root budget");
        var checked = new java.util.HashMap<String,java.nio.file.Path>();
        roots.forEach((id, path) -> {
            if (!id.matches("[A-Za-z0-9_.-]{1,128}")) throw new IllegalArgumentException("Root alias");
            checked.put(id, path.toAbsolutePath().normalize());
        });
        return Map.copyOf(checked);
    }

    private final Set<String> permissions;
    private final Menu menu = new Menu(I18n.text("plugins.menu"));
    private final ToolBar toolbar = new ToolBar();
    private final ContextMenu contextMenu = new ContextMenu();
    private final javafx.scene.layout.VBox bottomPanel = new javafx.scene.layout.VBox(8);
    private final javafx.scene.layout.HBox statusItems = new javafx.scene.layout.HBox(8);
    private final javafx.scene.layout.VBox sidePanel = new javafx.scene.layout.VBox(8);
    private final javafx.animation.PauseTransition documentEvents = new javafx.animation.PauseTransition(javafx.util.Duration.millis(100));
    private final Consumer<MarkdownEditor.Lifecycle> lifecycle = this::lifecycle;
    private void lifecycle(MarkdownEditor.Lifecycle kind) {
        publishDocumentEvent(kind == MarkdownEditor.Lifecycle.SAVED ? de.richmarkdown.plugins.DocumentEvent.Kind.SAVED : de.richmarkdown.plugins.DocumentEvent.Kind.OPENED);
        for (var binding : bindings.values()) if (binding.eventsV2 != null) binding.eventsV2.emit(kind == MarkdownEditor.Lifecycle.SAVED
                ? de.richmarkdown.plugins.DocumentEventV2.Kind.SAVED : de.richmarkdown.plugins.DocumentEventV2.Kind.OPENED);
    }
    private final Map<String, Binding> bindings = new HashMap<>();
    private final Set<Dialog<Void>> renderPreviews = new java.util.HashSet<>();
    private final List<Runnable> detach = new ArrayList<>();
    private EditorWindow window;
    private EditorPluginSidebar sidebar;
    private Runnable dockChanged = () -> {};
    private Consumer<Throwable> errorHandler = failure -> { };
    private boolean closed;
    private java.util.Map<String,byte[]> exportAssets = java.util.Map.of();
    private EditorInputRules input;
    private final EditorPluginDiagnosticGutter diagnosticGutter;
    private final FileSelection fileSelection;

    @FunctionalInterface
    interface FileSelection {
        java.io.File choose(javafx.stage.FileChooser chooser, javafx.stage.Window owner, boolean importing);
    }

    /** Bare editor opt-in. The host can place the supplied menu, toolbar and context menu. */
    public EditorPlugins(MarkdownEditor editor, PluginRegistry registry, Set<String> hostPermissions) {
        this(editor, registry, hostPermissions, (chooser, owner, importing) ->
                importing ? chooser.showOpenDialog(owner) : chooser.showSaveDialog(owner));
    }

    EditorPlugins(MarkdownEditor editor, PluginRegistry registry, Set<String> hostPermissions,
            FileSelection fileSelection) {
        EditorPane.checkThread();
        this.fileSelection = Objects.requireNonNull(fileSelection);
        this.editor = Objects.requireNonNull(editor);
        this.registry = Objects.requireNonNull(registry);
        this.permissions = Set.copyOf(hostPermissions);
        if (!de.richmarkdown.plugins.PluginManifest.supportedPermissions(2).containsAll(permissions)) {
            throw new IllegalArgumentException("Unknown host permission");
        }
        this.diagnosticGutter = new EditorPluginDiagnosticGutter(editor.getControl());
        if (permissions.contains("document.annotations")) {
            var annotations = new EditorAnnotationsPane(editor); sidePanel.getChildren().add(annotations);
            annotations.visibleProperty().addListener((obs, old, visible) -> refreshToolVisibility());
            detach.add(() -> { annotations.close(); sidePanel.getChildren().remove(annotations); });
        }
        menu.setId("menu.pluginContributions");
        menu.setVisible(false);
        toolbar.visibleProperty().bind(toolbar.managedProperty());
        toolbar.setManaged(false);
        bottomPanel.setVisible(false); bottomPanel.managedProperty().bind(bottomPanel.visibleProperty());
        statusItems.setVisible(false); statusItems.managedProperty().bind(statusItems.visibleProperty());
        sidePanel.setPrefWidth(280); sidePanel.setMaxWidth(400);
        sidePanel.setVisible(sidePanel.getChildren().stream().anyMatch(javafx.scene.Node::isVisible)); sidePanel.managedProperty().bind(sidePanel.visibleProperty());
        documentEvents.setOnFinished(event -> publishDocumentEvent(de.richmarkdown.plugins.DocumentEvent.Kind.CHANGED));
        editor.addLifecycleListener(lifecycle);
        detach.add(() -> { editor.removeLifecycleListener(lifecycle); documentEvents.stop(); documentEvents.setOnFinished(null); });
        var changes = new EditorPluginChanges(editor, this::documentChanged);
        detach.add(changes::close);
    }

    /** EditorPane opt-in; contributions follow pane disposal and presentation changes. */
    public EditorPlugins(EditorPane pane, PluginRegistry registry, Set<String> hostPermissions) {
        this(pane.getEditor(), registry, hostPermissions);
        window = pane.pluginContext();
        attachWindow(false);
        pane.addPluginChrome(toolbar);
        detach.add(() -> pane.removePluginChrome(toolbar));
    }

    /** Creates a standalone window registration. It does not enable plugins automatically. */
    public static EditorPlugins forWindow(EditorWindow window, PluginRegistry registry, Set<String> hostPermissions) {
        return forWindow(window, registry, hostPermissions, false);
    }

    /** Desktop registrations share the enclosing workspace's dock. */
    public static EditorPlugins forWindow(EditorWindow window, PluginRegistry registry, Set<String> hostPermissions,
            boolean workspaceDock) {
        var plugins = new EditorPlugins(window.getEditor(), registry, hostPermissions);
        plugins.window = window;
        plugins.attachWindow(workspaceDock);
        window.getChrome().getChildren().add(plugins.toolbar);
        plugins.detach.add(() -> window.getChrome().getChildren().remove(plugins.toolbar));
        return plugins;
    }

    private void attachWindow(boolean workspaceDock) {
        var contextMenus = new EditorPluginContextMenus(editor.getControl(), contextMenu, I18n.text("plugins.menu"));
        detach.add(contextMenus::close);
        var root = window.getEditorRoot();
        var previousCenter = root.getCenter();
        if (previousCenter instanceof javafx.scene.layout.HBox editorRow) {
            editorRow.getChildren().addFirst(diagnosticGutter);
            detach.add(() -> editorRow.getChildren().remove(diagnosticGutter));
        } else {
            root.setCenter(null);
            var previousGrow = javafx.scene.layout.HBox.getHgrow(previousCenter);
            var editorRow = new javafx.scene.layout.HBox(diagnosticGutter, previousCenter);
            javafx.scene.layout.HBox.setHgrow(previousCenter, javafx.scene.layout.Priority.ALWAYS);
            root.setCenter(editorRow);
            detach.add(() -> {
                editorRow.getChildren().clear();
                javafx.scene.layout.HBox.setHgrow(previousCenter, previousGrow);
                if (root.getCenter() == editorRow) root.setCenter(previousCenter);
            });
        }
        var dockRoot = workspaceDock ? (javafx.scene.layout.BorderPane) window.getWorkspace().getScene().getRoot() : root;
        if (workspaceDock) sidePanel.getStylesheets().setAll(root.getStylesheets());
        sidebar = new EditorPluginSidebar(dockRoot, sidePanel, workspaceDock);
        detach.add(sidebar::close);
        // Preserve the status bar's existing layout ancestry until a bottom tool is used.
        var previousBottom = root.getBottom();
        var bottom = new javafx.scene.layout.VBox();
        javafx.beans.value.ChangeListener<Boolean> showBottom = (observable, before, visible) -> {
            if (visible && bottom.getChildren().isEmpty() && root.getBottom() == previousBottom) {
                root.setBottom(null);
                bottom.getChildren().add(bottomPanel);
                if (previousBottom != null) bottom.getChildren().add(previousBottom);
                root.setBottom(bottom);
            }
        };
        bottomPanel.visibleProperty().addListener(showBottom);
        window.getStatusBar().getChildren().add(statusItems);
        detach.add(() -> {
            bottomPanel.visibleProperty().removeListener(showBottom);
            window.getStatusBar().getChildren().remove(statusItems);
            bottom.getChildren().clear();
            if (root.getBottom() == bottom) root.setBottom(previousBottom);
        });
        var bar = window.getCommandSurface().getMenuBar();
        var roots = bar.getMenus();
        int index = 0;
        while (index < roots.size() && !"menu.window".equals(roots.get(index).getId())
                && !"menu.help".equals(roots.get(index).getId())) index++;
        roots.add(index, menu);
        detach.add(() -> bar.getMenus().remove(menu));
        Runnable dispose = this::close;
        window.addFeatureDisposer(dispose);
        detach.add(() -> window.removeFeatureDisposer(dispose));
    }

    /** Host-owned plugin menu, visible while at least one plugin has a live registration. */
    public Menu getMenu() { requireOpen(); return menu; }
    /** Host-owned quick command toolbar. */
    public ToolBar getToolBar() { requireOpen(); return toolbar; }
    /** Host-owned context menu; hosts decide where to display it. */
    public ContextMenu getContextMenu() { requireOpen(); return contextMenu; }
    /** Tracks panel publication and selection for the desktop workspace. */
    public void onDockChange(Runnable change) {
        dockChanged = change;
        sidebar.onChange(change);
    }

    public Map<String, String> dockTitles() { return sidebar.titles(); }
    public String dockSelection() { return sidebar.selection(); }

    private boolean dockActive;

    public void mountDock(boolean active, String selected, Map<String, String> titles) {
        if (active && !dockActive) {
            var binding = bindings.get(selected);
            if (binding != null && binding.handle != null && binding.handle.manifest().apiVersion() == 2
                    && binding.tools.values().stream().anyMatch(tool -> tool.view.root().kind()
                            == de.richmarkdown.plugins.UiNode.Kind.VERTICAL_SPLIT))
                binding.requestedGeneration = -1;
        }
        dockActive = active;
        sidebar.available(titles);
        sidePanel.setVisible(sidePanel.getChildren().stream().anyMatch(javafx.scene.Node::isVisible));
        sidebar.mount(active);
        if (active) sidebar.select(selected);
    }

    /** Requests a panel only once per document and process generation. */
    public void requestPanel(String id) {
        var binding = bindings.get(id);
        if (binding == null || binding.handle == null || binding.handle.isStopped()
                || binding.handle.manifest().apiVersion() != 2 || !binding.handle.manifest().permissions().contains("ui.panels")
                || binding.requestedGeneration == binding.handle.generation()) return;
        if (binding.handle.isBusy()) {
            binding.showRetry.setOnFinished(_ -> requestPanel(id));
            binding.showRetry.playFromStart();
            return;
        }
        binding.requestedGeneration = binding.handle.generation();
        binding.handle.showView(binding.session.documentId()).whenComplete((_, failure) -> Platform.runLater(() -> {
            if (closed || bindings.get(id) != binding) return;
            if (failure instanceof java.util.concurrent.RejectedExecutionException) {
                binding.requestedGeneration = -1;
                requestPanel(id);
            } else if (failure != null) errorHandler.accept(failure);
            dockChanged.run();
        }));
    }

    /** Plugin tools and diagnostics. Window adapters group right-docked views into tabs.
     * Bare hosts decide where to place this container. */
    public javafx.scene.layout.VBox getSidePanel() { requireOpen(); return sidePanel; }
    /** Mounts the native bottom dock in a bare host; closing this registration detaches it. */
    public void mountBottomPanel(javafx.scene.layout.Pane host) { mount(host, bottomPanel); }
    /** Mounts native status slots in a bare host; closing this registration detaches them. */
    public void mountStatusItems(javafx.scene.layout.Pane host) { mount(host, statusItems); }
    private void mount(javafx.scene.layout.Pane host, javafx.scene.Node content) {
        requireOpen(); Objects.requireNonNull(host);
        if (content.getParent() == host) return;
        if (content.getParent() != null) throw new IllegalStateException("Plugin contribution is already mounted");
        host.getChildren().add(content);
        detach.add(() -> host.getChildren().remove(content));
    }
    /** Host-owned diagnostic margin. Bare hosts place it beside the editor at the same vertical origin. */
    public javafx.scene.layout.Region getDiagnosticGutter() { requireOpen(); return diagnosticGutter; }
    /** Receives command failures on FX. No raw plugin exception text crosses the broker. */
    public void setErrorHandler(Consumer<Throwable> handler) { requireOpen(); errorHandler = Objects.requireNonNull(handler); }

    /**
     * Supplies explicitly selected image bytes for resource exports (revision 7).
     * Keys match stored image references exactly; no path or network lookup is performed.
     * Copies the bounded input. Replacing it revokes captured, preparing and active resource exports in this host.
     * Call on FX; changes apply to existing and future plugin registrations.
     */
    public void setExportResources(java.util.Map<String,byte[]> resources) {
        requireOpen();
        var copy = PluginResourceBundles.copyAssets(resources);
        exportAssets = copy;
        bindings.values().forEach(binding -> binding.session.setExportAssets(copy));
    }

    /** Host-owned import/export actions for an enabled plugin; never exposed through the plugin context. */
    public EditorPluginFiles files(String id) {
        requireOpen();
        var binding = bindings.get(Objects.requireNonNull(id));
        if (binding == null || binding.handle == null || binding.handle.isStopped()) {
            throw new IllegalStateException("Plugin not enabled");
        }
        return new EditorPluginFiles(binding.session, binding.handle);
    }

    /** Refreshes this plugin's cached field values in one revision-checked native undo transaction. Call on FX. */
    public CompletionStage<Long> refreshFields(String id) {
        requireOpen(); var binding = bindings.get(Objects.requireNonNull(id));
        if (binding == null || binding.handle == null || binding.handle.isStopped()) return CompletableFuture.failedFuture(new IllegalStateException("Plugin not enabled"));
        return binding.session.refreshFields(field -> binding.handle.refreshField(binding.session.documentId(), field));
    }

    /** Explicit rendering across enabled providers, with deterministic priority and built-in fallback. */
    public EditorPluginRendering rendering() {
        requireOpen();
        return new EditorPluginRendering(editor, window, bindings.values().stream()
                .filter(binding -> binding.handle != null)
                .map(binding -> new EditorPluginRendering.Binding(binding.session, binding.handle)).toList(), renderPreviews, () -> closed);
    }

    /** Activates one installed plugin within this editor's scope. Completion runs after contribution registration on FX. */
    public CompletionStage<PluginRegistry.Handle> enable(String id) {
        return enable(id, permissions);
    }

    /** Includes registrations whose sandbox is still starting. Call on FX. */
    public boolean hasRegistration(String id) {
        requireOpen();
        return bindings.containsKey(Objects.requireNonNull(id));
    }

    /** Reports whether a plugin has a live registration in this editor. Call on FX. */
    public boolean isEnabled(String id) {
        requireOpen();
        Binding binding = bindings.get(Objects.requireNonNull(id));
        return binding != null && binding.handle != null && !binding.handle.isStopped();
    }

    /** Activates a plugin with an explicit subset of this host's permissions. Call on FX.
     * Repeated activation with the same consent returns the existing live handle.
     */
    public CompletionStage<PluginRegistry.Handle> enable(String id, Set<String> consent) {
        requireOpen();
        Set<String> granted = Set.copyOf(consent);
        if (!permissions.containsAll(granted)) throw new IllegalArgumentException("Consent exceeds host permissions");
        Binding existing = bindings.get(id);
        if (existing != null) {
            if (isEnabled(id) && existing.permissions.equals(granted)) {
                return CompletableFuture.completedFuture(existing.handle);
            }
            return CompletableFuture.failedFuture(new IllegalStateException("Plugin already registered"));
        }
        var binding = new Binding(new EditorPluginSession(editor, granted, view -> presentView(id, view)), granted);
        binding.session.setWorkspace(window, workspaceRoots);
        binding.session.setPluginId(id);
        binding.session.setExportAssets(exportAssets);
        bindings.put(id, binding);
        var result = new CompletableFuture<PluginRegistry.Handle>();
        binding.activation = registry.registerDocument(id, binding.session.documentId(), binding.session, () -> {
            binding.session.revoke();
            Platform.runLater(() -> remove(id, binding));
        }, granted).toCompletableFuture();
        binding.activation.whenComplete((registration, failure) -> Platform.runLater(() -> {
            var handle = registration == null ? null : registration.handle();
            if (failure != null || result.isCancelled() || closed || bindings.get(id) != binding
                    || handle == null || registration.isClosed() || handle.isStopped()) {
                if (registration != null) registration.close();
                remove(id, binding);
                result.completeExceptionally(failure != null ? failure : new IllegalStateException("Registration revoked"));
                return;
            }
            binding.registration = registration;
            binding.handle = handle;
            binding.session.setWidgetHandler(handle::widgetAction);
            binding.session.setHookHandler(handle::editorHook);
            binding.session.setUiHandler(view -> presentUi(id, binding, view));
            binding.session.setPreviewHandler(event -> handle.previewEvent(event));
            try {
                present(id, binding);
                if (binding.permissions.contains("document.events.v2") && handle.manifest().permissions().contains("document.events.v2"))
                    binding.eventsV2 = new EditorPluginEventsV2(editor, binding.session, handle::offerDocumentEventV2);
                if (binding.permissions.contains("document.events") && handle.manifest().permissions().contains("document.events")) {
                    handle.offerDocumentEvent(binding.session.documentEvent(de.richmarkdown.plugins.DocumentEvent.Kind.OPENED));
                }
                menu.setVisible(true);
                dockChanged.run();
                result.complete(handle);
            }
            catch (RuntimeException invalid) { registration.close(); remove(id, binding); result.completeExceptionally(invalid); }
        }));
        result.whenComplete((handle, failure) -> {
            if (result.isCancelled()) {
                binding.session.revoke();
                binding.activation.cancel(false);
                binding.activation.thenAccept(PluginRegistry.DocumentRegistration::close);
                Platform.runLater(() -> remove(id, binding));
            }
        });
        return result;
    }

    /** Revokes the session immediately and removes all of its presentations. */
    public void disable(String id) {
        requireOpen();
        closeRenderPreviews();
        Binding binding = bindings.get(id);
        if (binding == null) return;
        de.richmarkdown.plugins.DocumentEventV2 terminal = null;
        if (binding.eventsV2 != null && binding.handle != null && !binding.handle.isStopped()) {
            try { terminal = binding.eventsV2.capture(de.richmarkdown.plugins.DocumentEventV2.Kind.CLOSED); }
            catch (IllegalStateException | SecurityException revoked) { /* Revocation must still remove every presentation. */ }
        }
        binding.session.revoke();
        if (binding.registration != null) {
            if (terminal == null || binding.handle.isStopped()) binding.registration.close();
            else binding.handle.closeDocumentEventV2(terminal).whenComplete((value, failure) -> binding.registration.close());
        } else if (binding.activation != null) binding.activation.cancel(false);
        remove(id, binding);
    }

    /** Whether the active plugin declares editable settings, excluding private data fields. */
    public boolean hasSettings(String id) {
        if (!isEnabled(id)) return false;
        var binding = bindings.get(id);
        return binding.permissions.contains("settings") && binding.handle.manifest().permissions().contains("settings")
                && binding.handle.contributions().settings().fields().stream()
                        .anyMatch(field -> field.type() != de.richmarkdown.plugins.PluginSettings.Type.DATA);
    }

    /** Opens the same settings form as the plugin menu, owned by the invoking window. */
    public void showSettings(String id, javafx.stage.Window owner) {
        if (!hasSettings(id)) return;
        var binding = bindings.get(id);
        if (binding.settingsDialog == null || !binding.settingsDialog.isShowing()) {
            binding.settingsDialog = new de.richmarkdown.features.plugins.PluginSettingsDialog(
                    owner, id, binding.handle.contributions().settings(),
                    binding.handle::readSettings, binding.handle::writeSettings);
            binding.settingsDialog.show();
        }
    }

    private void present(String id, Binding binding) {
        var pluginMenu = new Menu(id);
        if (binding.handle.manifest().apiVersion() == 2 && binding.permissions.contains("document.fields") && binding.permissions.contains("document.edit")
                && binding.handle.manifest().permissions().contains("document.fields")) {
            var refresh = new MenuItem(I18n.text("plugins.fields.refresh"));
            refresh.setOnAction(event -> { refresh.setDisable(true); refreshFields(id).whenComplete((value, failure) -> Platform.runLater(() -> {
                refresh.setDisable(false); if (failure != null && !closed) errorHandler.accept(failure);
            })); });
            pluginMenu.getItems().add(refresh);
        }
        menu.getItems().add(pluginMenu);
        binding.removers.add(() -> menu.getItems().remove(pluginMenu));
        presentFiles(id, pluginMenu);
        presentRendering(binding, pluginMenu);
        var ribbonButtons = new javafx.scene.layout.HBox(6);
        for (var command : binding.permissions.contains("commands") ? binding.handle.contributions().commands()
                : List.<PluginContributions.Command>of()) {
            String label = id + " — " + command.title();
            var source = new MenuItem(label);
            Runnable invoke = () -> {
                if (binding.handle.isStopped()) return;
                source.setDisable(true);
                invokeCommand(binding, command.id())
                        .whenComplete((value, failure) -> Platform.runLater(() -> {
                            source.setDisable(binding.handle.isStopped());
                            if (failure != null && !closed && bindings.get(id) == binding) errorHandler.accept(failure);
                        }));
            };
            if (window != null) {
                AutoCloseable registration = window.getCommandRegistry().registerPluginCommand(
                        "plugin." + id + "/" + command.id(), source, invoke,
                        command.locations().contains(PluginContributions.Location.PALETTE), binding.handle.preferredShortcuts().getOrDefault(command.id(), ""));
                binding.removers.add(() -> closeRegistration(registration));
            } else source.setOnAction(event -> invoke.run());
            if (command.locations().contains(PluginContributions.Location.MENU)) pluginMenu.getItems().add(source);
            if (command.locations().contains(PluginContributions.Location.CONTEXT_MENU)) {
                var item = new MenuItem(label);
                item.disableProperty().bind(source.disableProperty());
                item.setOnAction(event -> source.fire());
                contextMenu.getItems().add(item);
                binding.removers.add(() -> { contextMenu.getItems().remove(item); item.disableProperty().unbind(); });
            }
            if (command.locations().contains(PluginContributions.Location.TOOLBAR)) {
                var button = button(label, source);
                toolbar.getItems().add(button);
                binding.removers.add(() -> { toolbar.getItems().remove(button); button.disableProperty().unbind(); });
            }
            if (command.locations().contains(PluginContributions.Location.RIBBON) && window != null) {
                var button = button(label, source);
                ribbonButtons.getChildren().add(button);
                binding.removers.add(() -> button.disableProperty().unbind());
            }
        }
        if (hasSettings(id)) {
            var settings = new MenuItem(I18n.text("plugins.settings"));
            settings.setOnAction(event -> {
                var scene = editor.getControl().getScene();
                showSettings(id, scene == null ? null : scene.getWindow());
            });
            if (!pluginMenu.getItems().isEmpty()) pluginMenu.getItems().add(new SeparatorMenuItem());
            pluginMenu.getItems().add(settings);
            binding.removers.add(() -> { if (binding.settingsDialog != null) binding.settingsDialog.close(); });
        }
        pluginMenu.setVisible(!pluginMenu.getItems().isEmpty());
        if (!ribbonButtons.getChildren().isEmpty()) {
            var tabs = window.getCommandSurface().getRibbon().getTabs().getTabs();
            var tab = new Tab(id, ribbonButtons);
            tabs.add(tab);
            binding.removers.add(() -> tabs.remove(tab));
        }
        toolbar.setManaged(!toolbar.getItems().isEmpty());
        rebuildInputRules();
    }

    private void presentRendering(Binding binding, Menu pluginMenu) {
        for (var provider : binding.handle.renderers().providers()) {
            var kind = provider.kind();
            if (kind == de.richmarkdown.plugins.PluginRenderers.Kind.PRINT || !binding.permissions.containsAll(Set.of(kind.permission() + ".v2", "document.read"))
                    || !binding.handle.manifest().permissions().contains(kind.permission() + ".v2")) continue;
            var item = new MenuItem(I18n.text("plugins.render." + kind.name().toLowerCase(java.util.Locale.ROOT)) + " — " + provider.title());
            item.setOnAction(event -> {
                try {
                    item.setDisable(true);
                    var renderer = new EditorPluginRendering(editor, window, List.of(new EditorPluginRendering.Binding(binding.session, binding.handle)), renderPreviews, () -> closed);
                    CompletionStage<?> operation = kind == de.richmarkdown.plugins.PluginRenderers.Kind.MARKDOWN
                            ? renderer.applyMarkdownV2(binding.handle.manifest().id(), provider.id()) : renderer.showPreviewV2(binding.handle.manifest().id(), provider.id());
                    operation.whenComplete((value, failure) -> Platform.runLater(() -> { item.setDisable(closed || binding.handle.isStopped()); if (failure != null && !closed) errorHandler.accept(failure); }));
                } catch (RuntimeException failure) { item.setDisable(false); errorHandler.accept(failure); }
            });
            pluginMenu.getItems().add(item);
        }
        for (var kind : de.richmarkdown.plugins.PluginRenderers.Kind.values()) {
            if (kind == de.richmarkdown.plugins.PluginRenderers.Kind.PRINT && window == null) continue;
            if (!binding.permissions.containsAll(Set.of(kind.permission(), "document.read"))
                    || binding.handle.renderers().providers().stream().noneMatch(provider -> provider.kind() == kind)) continue;
            var item = new MenuItem(I18n.text("plugins.render." + kind.name().toLowerCase(java.util.Locale.ROOT)));
            item.setOnAction(event -> {
                try {
                    item.setDisable(true);
                    var renderer = new EditorPluginRendering(editor, window,
                            List.of(new EditorPluginRendering.Binding(binding.session, binding.handle)), renderPreviews, () -> closed);
                    CompletionStage<?> operation = switch (kind) {
                        case MARKDOWN -> renderer.applyMarkdown();
                        case PREVIEW -> renderer.showPreview();
                        case PRINT -> renderer.print();
                    };
                    operation.whenComplete((value, failure) -> Platform.runLater(() -> {
                        item.setDisable(closed || binding.handle.isStopped());
                        if (failure != null && !closed) errorHandler.accept(failure);
                    }));
                } catch (RuntimeException failure) { item.setDisable(false); errorHandler.accept(failure); }
            });
            pluginMenu.getItems().add(item);
        }
    }

    private void presentFiles(String id, Menu pluginMenu) {
        var actions = files(id);
        for (var direction : de.richmarkdown.plugins.PluginFileFormats.Direction.values()) {
            var formats = actions.formats(direction);
            if (formats.isEmpty()) continue;
            var group = new Menu(I18n.text(direction == de.richmarkdown.plugins.PluginFileFormats.Direction.IMPORT
                    ? "plugins.files.import" : "plugins.files.export"));
            for (var format : formats) {
                var item = new MenuItem(format.title());
                item.setOnAction(event -> {
                    try {
                        var chooser = new javafx.stage.FileChooser();
                        chooser.setTitle(id + " — " + group.getText());
                        chooser.getExtensionFilters().add(new javafx.stage.FileChooser.ExtensionFilter(
                                format.title(), "*." + format.extension()));
                        var owner = editor.getControl().getScene() == null ? null : editor.getControl().getScene().getWindow();
                        boolean importing = direction == de.richmarkdown.plugins.PluginFileFormats.Direction.IMPORT;
                        var selected = fileSelection.choose(chooser, owner, importing);
                        if (selected == null) return;
                        item.setDisable(true);
                        CompletionStage<?> operation = importing ? actions.importFile(format.id(), selected.toPath())
                                : actions.exportFile(format.id(), selected.toPath());
                        operation.whenComplete((value, failure) -> Platform.runLater(() -> {
                            item.setDisable(closed || !bindings.containsKey(id));
                            if (failure != null && !closed && bindings.containsKey(id)) errorHandler.accept(failure);
                        }));
                    } catch (RuntimeException failure) { item.setDisable(false); errorHandler.accept(failure); }
                });
                group.getItems().add(item);
            }
            pluginMenu.getItems().add(group);
        }
    }

    private void documentChanged() {
        closeRenderPreviews();
        clearViews();
        for (var binding : bindings.values()) {
            for (var entry : List.copyOf(binding.tools.entrySet())) if (!entry.getValue().view.persistAcrossEdits()) {
                entry.getValue().close(); binding.tools.remove(entry.getKey());
            }
        }
        refreshToolVisibility();
        if (bindings.values().stream().anyMatch(binding -> binding.permissions.contains("document.events"))) documentEvents.playFromStart();
    }

    private void publishDocumentEvent(de.richmarkdown.plugins.DocumentEvent.Kind kind) {
        if (closed || !permissions.contains("document.events")) return;
        for (var binding : bindings.values()) {
            var handle = binding.handle;
            if (binding.permissions.contains("document.events") && handle != null && !handle.isStopped()
                    && handle.manifest().permissions().contains("document.events")) {
                try { handle.offerDocumentEvent(binding.session.documentEvent(kind)); }
                catch (IllegalStateException | java.util.concurrent.RejectedExecutionException revoked) {
                    // A watchdog may revoke between the status check and metadata capture.
                    if (binding.registration != null) binding.registration.close();
                }
            }
        }
    }

    private CompletionStage<Void> invokeCommand(Binding binding, String commandId) {
        var handle = binding.handle;
        var command = new PluginCommand(commandId, binding.session.documentId());
        for (var tool : binding.tools.values()) {
            var pending = tool.renderer.pendingEvent(tool.view);
            if (pending == null) continue;
            if (handle.isBusy()) return CompletableFuture.failedFuture(
                    new java.util.concurrent.RejectedExecutionException("Plugin stopped or busy"));
            tool.renderer.clearPending();
            return handle.uiEvent(pending, tool.generation).thenComposeAsync(_ -> {
                if (closed || binding.handle != handle || handle.isStopped()
                        || window != null && window.getWorkspace() != null
                        && window.getWorkspace().pluginTargetProperty().get() != window)
                    return CompletableFuture.failedFuture(new java.util.concurrent.CancellationException());
                return handle.execute(command);
            }, Platform::runLater);
        }
        return handle.execute(command);
    }

    /** Invokes a registered command within this editor's document scope. Call on FX. */
    public CompletionStage<Void> execute(String pluginId, String commandId) {
        requireOpen();
        var binding = bindings.get(pluginId);
        if (binding == null || !binding.permissions.contains("commands") || binding.handle == null) {
            return CompletableFuture.failedFuture(new SecurityException("Plugin command unavailable"));
        }
        return binding.handle.execute(new PluginCommand(commandId, binding.session.documentId()));
    }

    /** Pauses commands and lifecycle callbacks in this editor only. Input rules remain host evaluated. */
    public void pause(String id) {
        requireOpen();
        var binding = bindings.get(id);
        if (binding != null && binding.registration != null) binding.registration.pause();
    }

    /** Resumes callbacks and offers the newest document state. */
    public void resume(String id) {
        requireOpen();
        var binding = bindings.get(id);
        if (binding != null && binding.registration != null) binding.registration.resume();
    }

    private void presentView(String id, de.richmarkdown.plugins.PluginView view) {
        Binding binding = bindings.get(id);
        if (binding == null || closed) throw new IllegalStateException("Plugin registration revoked");
        var ranges = binding.session.diagnosticRanges(view);
        java.util.function.IntConsumer navigate = index -> {
            if (closed || bindings.get(id) != binding || binding.publishedView != view
                    || binding.handle == null || binding.handle.isStopped()) return;
            binding.session.navigateDiagnostic(view, index).whenComplete((ignored, failure) -> {
                if (failure != null) Platform.runLater(() -> {
                    if (!closed && bindings.get(id) == binding && binding.publishedView == view) errorHandler.accept(failure);
                });
            });
        };
        diagnosticGutter.replace(id, view, ranges, navigate);
        binding.publishedView = view;
        var content = new javafx.scene.layout.VBox(6);
        for (var panel : view.panels()) {
            var title = new Label(panel.title());
            var text = new Label(panel.text()); text.setWrapText(true);
            content.getChildren().addAll(title, text);
        }
        if (!view.diagnostics().isEmpty()) {
            var rows = new ListView<de.richmarkdown.plugins.PluginView.Diagnostic>(
                    javafx.collections.FXCollections.observableArrayList(view.diagnostics()));
            rows.setCellFactory(list -> new ListCell<>() {
                @Override protected void updateItem(de.richmarkdown.plugins.PluginView.Diagnostic diagnostic, boolean empty) {
                    super.updateItem(diagnostic, empty);
                    setText(empty || diagnostic == null ? null : diagnostic.severity() + " [" + diagnostic.start()
                            + ":" + diagnostic.end() + "] " + diagnostic.message());
                }
            });
            rows.setOnMouseClicked(event -> {
                if (event.getButton() == javafx.scene.input.MouseButton.PRIMARY && event.getClickCount() == 2
                        && rows.getSelectionModel().getSelectedIndex() >= 0) navigate.accept(rows.getSelectionModel().getSelectedIndex());
            });
            rows.setOnKeyPressed(event -> {
                if (event.getCode() == javafx.scene.input.KeyCode.ENTER && rows.getSelectionModel().getSelectedIndex() >= 0) {
                    navigate.accept(rows.getSelectionModel().getSelectedIndex()); event.consume();
                }
            });
            rows.setPrefHeight(Math.min(300, 30 + view.diagnostics().size() * 28));
            content.getChildren().add(rows);
        }
        if (binding.view != null) removeSideView(binding.view);
        binding.view = content.getChildren().isEmpty() ? null : new TitledPane(id, content);
        if (binding.view != null) {
            String title = view.panels().stream().map(de.richmarkdown.plugins.PluginView.Panel::title)
                    .filter(text -> !text.isBlank()).findFirst().orElse(id);
            sideContent(id, title).getChildren().add(binding.view);
        }
        refreshToolVisibility();
    }

    private void clearViews() {
        diagnosticGutter.clear();
        for (Binding binding : bindings.values()) {
            if (binding.view != null) removeSideView(binding.view);
            binding.view = null; binding.publishedView = null;
        }
        refreshToolVisibility();
    }

    private static Button button(String label, MenuItem source) {
        var button = new Button(label);
        button.disableProperty().bind(source.disableProperty());
        button.setOnAction(event -> source.fire());
        return button;
    }

    private static void closeRegistration(AutoCloseable registration) {
        try { registration.close(); }
        catch (Exception failure) { throw new IllegalStateException("Could not remove plugin command", failure); }
    }

    private void remove(String id, Binding binding) {
        closeRenderPreviews();
        EditorPane.checkThread();
        if (!bindings.remove(id, binding)) return;
        if (binding.eventsV2 != null) { binding.eventsV2.close(); binding.eventsV2 = null; }
        binding.showRetry.stop();
        binding.session.close();
        binding.tools.values().forEach(Tool::close); binding.tools.clear();
        diagnosticGutter.remove(id);
        binding.publishedView = null;
        if (binding.view != null) removeSideView(binding.view);
        binding.view = null;
        refreshToolVisibility();
        for (Runnable remover : binding.removers.reversed()) remover.run();
        binding.removers.clear();
        menu.setVisible(bindings.values().stream().anyMatch(other -> other.handle != null && !other.handle.isStopped()));
        toolbar.setManaged(!toolbar.getItems().isEmpty());
        rebuildInputRules();
    }

    private void rebuildInputRules() {
        var rules = bindings.values().stream()
                .filter(binding -> binding.permissions.contains("input.rules") && binding.handle != null && !binding.handle.isStopped())
                .flatMap(binding -> binding.handle.contributions().inputRules().stream()).toList();
        if (rules.isEmpty()) { if (input != null) input.close(); input = null; return; }
        if (input == null) input = new EditorInputRules(editor.getControl(), rules);
        else input.setRules(rules);
    }

    private void requireOpen() {
        EditorPane.checkThread();
        if (closed) throw new IllegalStateException("Plugin registration closed");
    }

    private void closeRenderPreviews() {
        if (renderPreviews.isEmpty()) return;
        for (var preview : List.copyOf(renderPreviews)) preview.close();
    }

    /** Revokes this editor's documents and UI; the final document registration stops its shared process. */
    @Override public void close() {
        EditorPane.checkThread();
        if (closed) return;
        // Built-in previews can be opened even after the last provider was disabled.
        closeRenderPreviews();
        for (String id : List.copyOf(bindings.keySet())) disable(id);
        closed = true; exportAssets = java.util.Map.of();
        for (Runnable remover : detach.reversed()) remover.run();
        detach.clear();
        toolbar.visibleProperty().unbind();
        sidePanel.managedProperty().unbind();
        clearViews();
        diagnosticGutter.close();
    }

    private javafx.scene.layout.VBox sideContent(String pluginId, String title) {
        return sidebar == null ? sidePanel : sidebar.content(pluginId, title);
    }

    private static void removeSideView(javafx.scene.Node node) {
        if (node.getParent() instanceof javafx.scene.layout.Pane parent) parent.getChildren().remove(node);
    }

    private void refreshToolVisibility() {
        if (sidebar != null) sidebar.refresh();
        sidePanel.setVisible(sidePanel.getChildren().stream().anyMatch(javafx.scene.Node::isVisible)); bottomPanel.setVisible(!bottomPanel.getChildren().isEmpty());
        dockChanged.run();
        statusItems.setVisible(!statusItems.getChildren().isEmpty()); toolbar.setManaged(!toolbar.getItems().isEmpty());
    }
    private void presentUi(String pluginId, Binding binding, de.richmarkdown.plugins.UiView view) {
        requireOpen();
        if (!binding.session.documentId().equals(view.documentId()) || binding.handle == null || binding.handle.isStopped()) throw new SecurityException("UI registration revoked");
        if (!binding.tools.containsKey(view.id()) && binding.tools.size() >= 4) throw new IllegalArgumentException("View budget exceeded");
        int slots = view.status().size() + binding.tools.values().stream().filter(tool -> !tool.view.id().equals(view.id())).mapToInt(tool -> tool.view.status().size()).sum();
        int commands = view.commands().size() + binding.tools.values().stream().filter(tool -> !tool.view.id().equals(view.id())).mapToInt(tool -> tool.view.commands().size()).sum();
        if (slots > 2 || commands > 32) throw new IllegalArgumentException("Contribution budget exceeded");
        var old = binding.tools.remove(view.id());
        var state = old == null ? null : PluginUiRenderer.ViewState.capture(old.node);
        boolean rightDock = view.dock() == de.richmarkdown.plugins.UiView.Dock.RIGHT;
        var dock = rightDock ? sideContent(pluginId, view.title()) : bottomPanel;
        int previousPosition = old == null ? -1 : dock.getChildren().indexOf(old.node);
        if (old != null) old.close();
        var tool = new Tool(); tool.view = view;
        tool.generation = binding.handle.generation();
        if (rightDock) binding.requestedGeneration = tool.generation;
        try {
            java.util.function.BiConsumer<String,Map<String,String>> dispatch = (controlId, values) -> {
                if (closed || binding.handle.isStopped() || tool.generation != binding.handle.generation()
                        || bindings.get(pluginId) != binding
                        || binding.tools.get(view.id()) != tool) return;
                if (tool.events.size() >= 8) {
                    errorHandler.accept(new java.util.concurrent.RejectedExecutionException("UI event queue full"));
                    return;
                }
                tool.events.addLast(new PendingUiEvent(new de.richmarkdown.plugins.UiEvent(
                        view.documentId(), view.id(), controlId, "action", values),
                        System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(10)));
                dispatchUiEvents(binding, tool);
            };
            var renderer = new PluginUiRenderer(dispatch); tool.removers.add(renderer::close);
            tool.renderer = renderer;
            renderer.onNetworkConfiguration(() -> {
                if (!binding.permissions.contains("net.http.async")) {
                    errorHandler.accept(new SecurityException("Network permission unavailable"));
                    return;
                }
                try {
                    de.richmarkdown.features.plugins.PluginManager.configureNetwork(
                            editor.getControl().getScene().getWindow(), registry, pluginId);
                } catch (RuntimeException failure) {
                    errorHandler.accept(failure);
                }
            });
            var node = renderer.tool(view);
            tool.node = node;
            if (rightDock) {
                if (sidebar == null) {
                    node.setMinWidth(245);
                    node.setPrefWidth(320);
                    node.setMaxWidth(420);
                } else {
                    node.setMaxWidth(Double.MAX_VALUE);
                }
                javafx.scene.layout.VBox.setVgrow(node, javafx.scene.layout.Priority.ALWAYS);
            }
            dock.getChildren().add(previousPosition < 0 ? dock.getChildren().size() : previousPosition, node);
            tool.removers.add(() -> dock.getChildren().remove(node));
            var radios = new HashMap<String,ToggleGroup>();
            for (var command : view.commands()) {
                String id = "plugin." + pluginId + "/ui/" + view.id() + "/" + command.id();
                MenuItem item;
                if (command.kind() == de.richmarkdown.plugins.UiCommand.Kind.TOGGLE) { var check = new CheckMenuItem(); check.setSelected(command.state().selected()); item = check; }
                else if (command.kind() == de.richmarkdown.plugins.UiCommand.Kind.RADIO) {
                    var radio = new RadioMenuItem(); radio.setToggleGroup(radios.computeIfAbsent(command.radioGroup(), key -> new ToggleGroup()));
                    radio.setSelected(command.state().selected()); item = radio;
                } else item = new MenuItem();
                item.setText(pluginId + " — " + command.state().label()); item.setDisable(!command.state().enabled()); item.setVisible(command.state().visible());
                item.getProperties().put("command.description", command.state().description());
                if (!command.iconId().isEmpty()) item.setGraphic(icon(command.iconId()));
                Runnable action = () -> {
                    boolean selected = item instanceof CheckMenuItem check ? check.isSelected() : item instanceof RadioMenuItem radio && radio.isSelected();
                    dispatch.accept(command.id(), Map.of("selected", Boolean.toString(selected)));
                };
                if (window != null) {
                    var registration = window.getCommandRegistry().registerPluginCommand(id, item, action, command.locations().contains(PluginContributions.Location.PALETTE), command.preferredShortcut());
                    tool.removers.add(() -> closeRegistration(registration));
                } else item.setOnAction(event -> action.run());
                if (command.locations().contains(PluginContributions.Location.MENU)) {
                    Menu anchor = menu;
                    if (window != null && command.menuAnchor() != de.richmarkdown.plugins.UiCommand.MenuAnchor.PLUGINS) {
                        String wanted = "menu." + command.menuAnchor().name().toLowerCase(java.util.Locale.ROOT);
                        anchor = window.getCommandSurface().getMenuBar().getMenus().stream().filter(candidate -> wanted.equals(candidate.getId())).findFirst().orElse(menu);
                    }
                    anchor.getItems().add(item); Menu target = anchor; tool.removers.add(() -> target.getItems().remove(item));
                }
                if (command.locations().contains(PluginContributions.Location.CONTEXT_MENU)) {
                    var copy = new MenuItem(item.getText()); copy.disableProperty().bind(item.disableProperty()); copy.visibleProperty().bind(item.visibleProperty());
                    copy.setOnAction(event -> { if (item instanceof CheckMenuItem check) check.setSelected(!check.isSelected()); if (item instanceof RadioMenuItem radio) radio.setSelected(true); item.fire(); });
                    contextMenu.getItems().add(copy); tool.removers.add(() -> { contextMenu.getItems().remove(copy); copy.disableProperty().unbind(); copy.visibleProperty().unbind(); });
                }
                for (var location : java.util.List.of(PluginContributions.Location.TOOLBAR, PluginContributions.Location.RIBBON)) {
                    if (!command.locations().contains(location) || location == PluginContributions.Location.RIBBON && window == null) continue;
                    javafx.scene.control.ButtonBase button = command.kind() == de.richmarkdown.plugins.UiCommand.Kind.ACTION ? new Button(command.state().label()) : new ToggleButton(command.state().label());
                    if (button instanceof ToggleButton toggle) {
                        if (item instanceof CheckMenuItem check) { toggle.selectedProperty().bindBidirectional(check.selectedProperty()); tool.removers.add(() -> toggle.selectedProperty().unbindBidirectional(check.selectedProperty())); }
                        else if (item instanceof RadioMenuItem radio) { toggle.selectedProperty().bindBidirectional(radio.selectedProperty()); tool.removers.add(() -> toggle.selectedProperty().unbindBidirectional(radio.selectedProperty())); }
                    }
                    button.disableProperty().bind(item.disableProperty()); button.visibleProperty().bind(item.visibleProperty()); button.managedProperty().bind(button.visibleProperty());
                    tool.removers.add(() -> { button.disableProperty().unbind(); button.visibleProperty().unbind(); button.managedProperty().unbind(); button.setOnAction(null); });
                    button.setTooltip(new Tooltip(command.state().description())); if (!command.iconId().isEmpty()) button.setGraphic(icon(command.iconId()));
                    button.setOnAction(event -> {
                        if (item instanceof CheckMenuItem check && button instanceof ToggleButton toggle) check.setSelected(toggle.isSelected());
                        if (item instanceof RadioMenuItem radio) radio.setSelected(true);
                        item.fire();
                    });
                    if (location == PluginContributions.Location.RIBBON) {
                        var tabs = window.getCommandSurface().getRibbon().getTabs().getTabs(); var tab = new Tab(command.state().label(), new javafx.scene.layout.HBox(6, button)); tabs.add(tab);
                        tool.removers.add(() -> tabs.remove(tab));
                    } else { toolbar.getItems().add(button); tool.removers.add(() -> toolbar.getItems().remove(button)); }
                }
            }
            for (var slot : view.status()) {
                var button = new Button(slot.text()); button.setTooltip(new Tooltip(slot.tooltip()));
                if (!slot.iconId().isEmpty()) button.setGraphic(icon(slot.iconId()));
                button.getStyleClass().add("rme-plugin-status"); button.setOnAction(event -> { if (!slot.actionId().isEmpty()) dispatch.accept(slot.actionId(), Map.of()); });
                statusItems.getChildren().add(button); tool.removers.add(() -> statusItems.getChildren().remove(button));
            }
            binding.tools.put(view.id(), tool); refreshToolVisibility();
            if (node.getScene() != null) {
                // ScrollPane attaches its content when the skin is created.
                if (view.root().kind() == de.richmarkdown.plugins.UiNode.Kind.VERTICAL_SPLIT) node.applyCss();
                if (state != null) state.restore(node);
            }
            if (rightDock && sidebar != null && renderer.requestsFocus()
                    && sidebar.mounted()) {
                sidebar.select(pluginId);
                node.applyCss();
            }
            renderer.focusComposer();
        } catch (RuntimeException invalid) { tool.close(); refreshToolVisibility(); throw invalid; }
    }
    private static javafx.scene.Node icon(String id) {
        String command = switch (id) {
            case "check" -> "edit.uniqueLines"; case "edit" -> "menu.edit"; case "search" -> "menu.findReplace";
            case "info" -> "menu.about"; case "warning" -> "links.checkLocal"; case "refresh" -> "menu.redo";
            default -> "plugins.manage";
        };
        return de.richmarkdown.ui.CommandIcons.create(command, 16);
    }
    /** UI events may arrive during a document or network callback. Retry only rejected admission. */
    private void dispatchUiEvents(Binding binding, Tool tool) {
        if (closed || binding.tools.get(tool.view.id()) != tool || binding.handle.isStopped()
                || tool.dispatching || tool.events.isEmpty()) return;
        if (tool.generation != binding.handle.generation()) {
            tool.events.clear();
            return;
        }
        var pendingEvent = tool.events.getFirst();
        if (System.nanoTime() >= pendingEvent.deadline()) {
            tool.events.removeFirst();
            errorHandler.accept(new java.util.concurrent.RejectedExecutionException("UI event admission timed out"));
            dispatchUiEvents(binding, tool);
            return;
        }
        if (binding.handle.isBusy()) {
            tool.retry.setOnFinished(_ -> dispatchUiEvents(binding, tool));
            tool.retry.playFromStart();
            return;
        }
        tool.retry.stop();
        tool.dispatching = true;
        binding.handle.uiEvent(pendingEvent.event(), tool.generation).whenComplete((_, failure) -> Platform.runLater(() -> {
            tool.dispatching = false;
            if (binding.tools.get(tool.view.id()) != tool || closed) return;
            if (failure instanceof java.util.concurrent.RejectedExecutionException
                    && "Plugin stopped or busy".equals(failure.getMessage()) && !binding.handle.isStopped()) {
                tool.retry.setOnFinished(_ -> dispatchUiEvents(binding, tool));
                tool.retry.playFromStart();
                return;
            }
            tool.events.removeFirst();
            if (failure != null) errorHandler.accept(failure);
            dispatchUiEvents(binding, tool);
        }));
    }

    private record PendingUiEvent(de.richmarkdown.plugins.UiEvent event, long deadline) { }

    private static final class Tool implements AutoCloseable {
        de.richmarkdown.plugins.UiView view;
        javafx.scene.Node node;
        PluginUiRenderer renderer;
        final List<Runnable> removers = new ArrayList<>();
        final java.util.ArrayDeque<PendingUiEvent> events = new java.util.ArrayDeque<>();
        final javafx.animation.PauseTransition retry = new javafx.animation.PauseTransition(javafx.util.Duration.millis(50));
        long generation;
        boolean dispatching;
        @Override public void close() {
            retry.stop();
            retry.setOnFinished(null);
            events.clear();
            for (var remove : removers.reversed()) remove.run();
            removers.clear();
        }
    }

    private static final class Binding {
        final EditorPluginSession session;
        final Set<String> permissions;
        final List<Runnable> removers = new ArrayList<>();
        final Map<String,Tool> tools = new HashMap<>();
        long requestedGeneration = -1;
        final javafx.animation.PauseTransition showRetry = new javafx.animation.PauseTransition(javafx.util.Duration.millis(60));
        EditorPluginEventsV2 eventsV2;
        PluginRegistry.Handle handle;
        PluginRegistry.DocumentRegistration registration;
        CompletableFuture<PluginRegistry.DocumentRegistration> activation;
        TitledPane view;
        de.richmarkdown.plugins.PluginView publishedView;
        de.richmarkdown.features.plugins.PluginSettingsDialog settingsDialog;
        Binding(EditorPluginSession session, Set<String> permissions) {
            this.session = session;
            this.permissions = permissions;
        }
    }
}
