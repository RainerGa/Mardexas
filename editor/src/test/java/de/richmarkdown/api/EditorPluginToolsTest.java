/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.*;
import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.FieldDecoration;
import com.gluonhq.richtextarea.model.Fields;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.ui.EditorWindow;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarOutputStream;
import javafx.scene.control.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginToolsTest {
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void fieldRefreshAndNetworkActionsRespectTheActivePluginAndItsGrants() throws Exception {
        var grants = Set.of("commands", "document.read", "document.edit", "document.fields",
                "ui.panels", "ui.commands.v2", "ui.statusbar");
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var manifest = new PluginManifest("example.tools", "1", 2, "publisher", PluginPerformanceFixture.class.getName(), grants);
        var policy = new PluginPolicy(Map.of("publisher", keys.getPublic()), Set.of("example.tools"), Set.of(), grants);
        var bytes = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(bytes)) { jar.finish(); }
        var archive = temporary.resolve("tools.mpx");
        Files.write(archive, PluginPackager.sign(JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8),
                bytes.toByteArray(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("store"));
        store.install(archive, policy);
        var callbacks = new java.util.concurrent.CopyOnWriteArrayList<String>();
        var errors = new ArrayList<Throwable>();
        try (var registry = new PluginRegistry(store, policy, verified -> new Transport(
                new AtomicInteger(), new AtomicInteger(), "Results", callbacks), event -> { }, Duration.ofSeconds(5))) {
            var window = FxTestUtil.callAndWait(EditorWindow::new);
            var plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, grants));
            try {
                FxTestUtil.runAndWait(() -> {
                    window.show();
                    plugins.setErrorHandler(errors::add);
                    var own = new Fields.PluginField("own", "example.tools", "ref", "{}", "x");
                    var other = new Fields.PluginField("other", "example.other", "ref", "{}", "y");
                    window.getEditor().replaceDocument(new Document("xy", List.of(
                            new DecorationModel(0, 1, new FieldDecoration(own), null),
                            new DecorationModel(1, 1, new FieldDecoration(other), null)), 0));
                });
                GuiTestSupport.pulses();
                var handle = FxTestUtil.callAndWait(() -> plugins.enable("example.tools"))
                        .toCompletableFuture().get(8, TimeUnit.SECONDS);
                var refresh = FxTestUtil.callAndWait(() -> {
                    var menu = (Menu) plugins.getMenu().getItems().getFirst();
                    var item = menu.getItems().stream().filter(entry -> entry.getText()
                            .equals(de.richmarkdown.i18n.I18n.text("plugins.fields.refresh"))).findFirst().orElseThrow();
                    item.fire();
                    assertTrue(item.isDisable());
                    return item;
                });
                GuiTestSupport.awaitCondition(() -> !refresh.isDisable(), "Field refresh completed");
                FxTestUtil.runAndWait(() -> {
                    assertTrue(errors.isEmpty());
                    assertEquals("updatedy", window.getEditor().getDocumentSnapshot().getText());
                    assertEquals(List.of("field=own"), callbacks);
                });
                FxTestUtil.callAndWait(() -> plugins.execute("example.tools", "tools"))
                        .toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    plugins.mountDock(true, "example.tools", Map.of());
                    var tabs = (TabPane) plugins.getSidePanel().getChildren().getFirst();
                    var panel = ((ScrollPane) tabs.getSelectionModel().getSelectedItem().getContent()).getContent();
                    panel.applyCss();
                    var network = (Button) panel.lookup("#plugin-ui-network");
                    assertNotNull(network);
                    network.fire();
                    assertEquals(1, errors.size());
                    assertInstanceOf(SecurityException.class, errors.getFirst());
                });
                GuiTestSupport.awaitCondition(() -> callbacks.contains("network=") && !handle.isBusy(), "Network button callback");
                FxTestUtil.runAndWait(() -> {
                    plugins.disable("example.tools");
                    assertThrows(IllegalStateException.class, () -> plugins.files("example.tools"));
                });
                assertThrows(java.util.concurrent.ExecutionException.class, () -> FxTestUtil.callAndWait(
                        () -> plugins.refreshFields("example.tools")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            } finally {
                FxTestUtil.runAndWait(() -> { plugins.close(); window.disposeFeatures(); window.hide(); });
            }
        }
    }

    @Test void customWindowLayoutRestoresCenterGrowthAfterPluginDisposal() throws Exception {
        var policy = new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of());
        var store = new PluginStore(temporary.resolve("store"));
        try (var registry = new PluginRegistry(store, policy, verified -> {
            throw new AssertionError("Unexpected plugin launch");
        }, event -> {}, Duration.ofSeconds(5))) {
            FxTestUtil.runAndWait(() -> {
                var window = new EditorWindow();
                var root = window.getEditorRoot();
                var previous = root.getCenter();
                var custom = new javafx.scene.layout.StackPane();
                var bottom = root.getBottom();
                javafx.scene.layout.HBox.setHgrow(custom, javafx.scene.layout.Priority.SOMETIMES);
                root.setCenter(custom);
                try {
                    var plugins = EditorPlugins.forWindow(window, registry, Set.of());
                    try {
                        var row = (javafx.scene.layout.HBox) root.getCenter();
                        assertEquals(List.of(plugins.getDiagnosticGutter(), custom), row.getChildren());
                        assertEquals(javafx.scene.layout.Priority.ALWAYS, javafx.scene.layout.HBox.getHgrow(custom));
                    } finally {
                        plugins.close();
                    }
                    assertSame(custom, root.getCenter());
                    assertSame(bottom, root.getBottom());
                    assertEquals(javafx.scene.layout.Priority.SOMETIMES, javafx.scene.layout.HBox.getHgrow(custom));
                } finally {
                    root.setCenter(previous);
                    window.disposeFeatures();
                    window.hide();
                }
            });
        }
    }

    @Test void panelToggleRibbonStatusAndRegistryAreUpdatedAndDisposedTogether() throws Exception {
        var grants = Set.of("commands", "document.read", "ui.panels", "ui.commands.v2", "ui.statusbar");
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var manifest = new PluginManifest("example.tools", "1", 2, "publisher", PluginPerformanceFixture.class.getName(), grants);
        var policy = new PluginPolicy(Map.of("publisher", keys.getPublic()), Set.of("example.tools", "example.other"), Set.of(), grants);
        var bytes = new ByteArrayOutputStream(); try (var jar = new JarOutputStream(bytes)) { jar.finish(); }
        Path archive = temporary.resolve("tools.mpx"); Files.write(archive, PluginPackager.sign(JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8), bytes.toByteArray(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
        var otherManifest = new PluginManifest("example.other", "1", 2, "publisher", PluginPerformanceFixture.class.getName(), grants);
        Path otherArchive = temporary.resolve("other.mpx");
        Files.write(otherArchive, PluginPackager.sign(JSON.toJson(otherManifest).getBytes(StandardCharsets.UTF_8), bytes.toByteArray(), keys.getPrivate()));
        store.install(otherArchive, policy);
        var clicks = new AtomicInteger();
        var requests = new AtomicInteger();
        var callbacks = new java.util.concurrent.CopyOnWriteArrayList<String>();
        try (var registry = new PluginRegistry(store, policy, verified -> new Transport(clicks, requests,
                verified.manifest().id().equals("example.tools") ? "Results" : "Other", callbacks),
                event -> { }, Duration.ofSeconds(5))) {
            var window = FxTestUtil.callAndWait(EditorWindow::new);
            var center = FxTestUtil.callAndWait(() -> window.getEditorRoot().getCenter());
            var bottom = FxTestUtil.callAndWait(() -> window.getEditorRoot().getBottom());
            var plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, grants));
            try {
                assertThrows(IllegalStateException.class, () -> plugins.setWorkspaceRoots(Map.of()));
                FxTestUtil.runAndWait(() -> {
                    assertSame(center, window.getEditorRoot().getCenter());
                    assertSame(bottom, window.getEditorRoot().getBottom());
                    window.show();
                }); GuiTestSupport.pulses();
                var handle = FxTestUtil.callAndWait(() -> plugins.enable("example.tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    plugins.setWorkspaceRoots(Map.of("project", temporary));
                    plugins.setWorkspaceRoots("example.tools", Map.of("project", temporary));
                    assertThrows(IllegalArgumentException.class, () -> plugins.setWorkspaceRoots(Map.of("../bad", temporary)));
                    assertThrows(IllegalStateException.class, () -> plugins.setWorkspaceRoots("inactive", Map.of()));
                    var tooMany = new HashMap<String, Path>();
                    for (int i = 0; i < 17; i++) tooMany.put("root" + i, temporary);
                    assertThrows(IllegalArgumentException.class, () -> plugins.setWorkspaceRoots(tooMany));
                    tooMany.remove("root16");
                    plugins.setWorkspaceRoots(tooMany);
                    plugins.setWorkspaceRoots(Map.of("project", temporary));
                    assertThrows(IllegalArgumentException.class,
                            () -> plugins.setWorkspaceRoots(Map.of("x".repeat(129), temporary)));
                    plugins.requestPanel("missing");
                    plugins.requestPanel("example.tools");
                    plugins.requestPanel("example.tools");
                });
                GuiTestSupport.awaitCondition(() -> requests.get() == 1 && !handle.isBusy(), "One panel request per generation");
                FxTestUtil.callAndWait(() -> plugins.execute("example.tools", "tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    plugins.requestPanel("example.tools");
                    assertEquals(1, requests.get());
                    assertEquals("Results", plugins.dockTitles().get("example.tools"));
                    plugins.mountDock(true, "example.tools", Map.of());
                    assertEquals("example.tools", plugins.dockSelection());
                    assertEquals(1, plugins.getSidePanel().getChildren().size());
                    assertNotSame(bottom, window.getEditorRoot().getBottom());
                    assertSame(window.getEditorRoot().getBottom(), bottom.getParent());
                    assertEquals(2, window.getStatusBar().lookupAll(".rme-plugin-status").size());
                    var toggle = (ToggleButton)plugins.getToolBar().getItems().getFirst(); assertFalse(toggle.isSelected()); toggle.fire();
                });
                GuiTestSupport.awaitCondition(() -> clicks.get() == 1 && !handle.isBusy(), "UI callback must finish");
                FxTestUtil.runAndWait(() -> {
                    var radio = (ToggleButton) plugins.getToolBar().getItems().get(1);
                    var edit = window.getCommandSurface().getMenuBar().getMenus().stream()
                            .filter(menu -> "menu.edit".equals(menu.getId())).findFirst().orElseThrow();
                    var option = edit.getItems().stream().filter(RadioMenuItem.class::isInstance)
                            .map(RadioMenuItem.class::cast).filter(item -> item.getText().endsWith(" — Option"))
                            .findFirst().orElseThrow();
                    assertFalse(option.isSelected());
                    assertFalse(radio.isSelected());
                    plugins.getContextMenu().getItems().stream().filter(item -> item.getText().endsWith(" — Option"))
                            .findFirst().orElseThrow().fire();
                    assertTrue(option.isSelected());
                    assertTrue(radio.isSelected());
                    var action = (Button) plugins.getToolBar().getItems().get(2);
                    assertEquals("Refresh", action.getText());
                    assertNotNull(action.getGraphic());
                    action.fire();
                });
                GuiTestSupport.awaitCondition(() -> clicks.get() == 3 && !handle.isBusy(), "Queued callbacks delivered in order");
                FxTestUtil.runAndWait(() -> {
                    var status = window.getStatusBar().lookupAll(".rme-plugin-status").stream()
                            .filter(Button.class::isInstance).map(Button.class::cast).findFirst().orElseThrow();
                    status.fire();
                    assertTrue(window.getCommandSurface().getRibbon().getTabs().getTabs().stream()
                            .anyMatch(tab -> tab.getText().equals("example.tools")));
                });
                GuiTestSupport.awaitCondition(() -> clicks.get() == 4 && !handle.isBusy(), "Status click delivered");
                FxTestUtil.runAndWait(() -> {
                    var toggle = (ToggleButton)plugins.getToolBar().getItems().getFirst(); assertTrue(toggle.isSelected());
                    var item = (CheckMenuItem)plugins.getMenu().getItems().stream().filter(CheckMenuItem.class::isInstance).findFirst().orElseThrow(); assertTrue(item.isSelected());
                    assertTrue(window.getCommandRegistry().ids().contains("plugin.example.tools/ui/results/toggle"));
                    assertTrue(window.getCommandSurface().getRibbon().getTabs().getTabs().stream().anyMatch(tab -> tab.getText().equals("Toggle")));
                });
                var errors = new ArrayList<Throwable>();
                FxTestUtil.runAndWait(() -> {
                    plugins.setErrorHandler(errors::add);
                    var refresh = (Button) plugins.getToolBar().getItems().get(2);
                    for (int attempt = 0; attempt < 9; attempt++) refresh.fire();
                    assertEquals(1, errors.size());
                    assertInstanceOf(java.util.concurrent.RejectedExecutionException.class, errors.getFirst());
                });
                GuiTestSupport.awaitCondition(() -> clicks.get() == 12 && !handle.isBusy(), "Eight queued callbacks");
                FxTestUtil.runAndWait(() -> {
                    var tabs = (TabPane) plugins.getSidePanel().getChildren().getFirst();
                    var panel = ((ScrollPane) tabs.getSelectionModel().getSelectedItem().getContent()).getContent();
                    panel.applyCss();
                    var field = (TextField) panel.lookup("#plugin-ui-filter");
                    assertNotNull(field);
                    field.setText("Last value");
                    var command = (Menu) plugins.getMenu().getItems().getFirst();
                    command.getItems().getFirst().fire();
                });
                GuiTestSupport.awaitCondition(() -> callbacks.getLast().equals("execute") && !handle.isBusy(),
                        "Pending edit must reach the plugin before the command");
                assertEquals(List.of("filter=Last value", "execute"), callbacks.subList(callbacks.size() - 2, callbacks.size()));
                FxTestUtil.runAndWait(() -> {
                    window.getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document("Edit"));
                }); GuiTestSupport.pulses();
                var otherHandle = FxTestUtil.callAndWait(() -> plugins.enable("example.other")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.callAndWait(() -> plugins.execute("example.other", "tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    var tabs = (TabPane) plugins.getSidePanel().getChildren().getFirst();
                    assertEquals(List.of("Results", "Other"), tabs.getTabs().stream().map(Tab::getText).toList());
                    assertEquals("Results", tabs.getSelectionModel().getSelectedItem().getText());
                    tabs.getSelectionModel().select(1);
                });
                FxTestUtil.callAndWait(() -> plugins.execute("example.tools", "tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    var tabs = (TabPane) plugins.getSidePanel().getChildren().getFirst();
                    assertEquals(2, tabs.getTabs().size());
                    assertEquals("Other", tabs.getSelectionModel().getSelectedItem().getText());
                    plugins.disable("example.tools");
                    assertEquals(1, tabs.getTabs().size());
                    assertEquals("Other", tabs.getSelectionModel().getSelectedItem().getText());
                    plugins.disable("example.other");
                    assertTrue(plugins.getSidePanel().getChildren().isEmpty()); assertTrue(window.getStatusBar().lookupAll(".rme-plugin-status").isEmpty());
                    assertTrue(plugins.getToolBar().getItems().isEmpty()); assertFalse(window.getCommandRegistry().ids().contains("plugin.example.tools/ui/results/toggle"));
                    assertFalse(window.getCommandSurface().getRibbon().getTabs().getTabs().stream().anyMatch(tab -> tab.getText().equals("Toggle")));
                    assertTrue(plugins.getContextMenu().getItems().isEmpty());
                    assertFalse(window.getCommandSurface().getRibbon().getTabs().getTabs().stream()
                            .anyMatch(tab -> tab.getText().equals("example.tools")));
                    assertFalse(window.getCommandSurface().getMenuBar().getMenus().stream()
                            .flatMap(menu -> menu.getItems().stream()).anyMatch(item -> item.getText() != null
                            && item.getText().endsWith(" — Option")));
                });
                handle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
                otherHandle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    var bottomHost = new javafx.scene.layout.VBox(); var statusHost = new javafx.scene.layout.HBox();
                    var bare = new EditorPlugins(window.getEditor(), registry, Set.of());
                    try {
                        bare.mountBottomPanel(bottomHost); bare.mountStatusItems(statusHost);
                        bare.mountBottomPanel(bottomHost); assertEquals(1, bottomHost.getChildren().size());
                        assertEquals(1, statusHost.getChildren().size());
                        assertThrows(IllegalStateException.class, () -> bare.mountBottomPanel(new javafx.scene.layout.VBox()));
                    } finally { bare.close(); }
                    assertTrue(bottomHost.getChildren().isEmpty()); assertTrue(statusHost.getChildren().isEmpty());
                    assertThrows(IllegalStateException.class, () -> bare.setWorkspaceRoots(Map.of()));
                    assertThrows(IllegalStateException.class, () -> bare.setExportResources(Map.of()));
                    assertThrows(IllegalStateException.class, bare::getSidePanel);
                });
            } finally { FxTestUtil.runAndWait(() -> {
                plugins.close();
                assertSame(center, window.getEditorRoot().getCenter());
                assertSame(bottom, window.getEditorRoot().getBottom());
                assertNull(window.getEditorRoot().getRight());
                window.disposeFeatures(); window.hide();
            }); }
        }
    }
    private static JsonObject message(long id, String method, Object argument) {
        var value = new JsonObject(); value.addProperty("id", id);
        if (method.equals("result")) value.add("result", JSON.toJsonTree(argument));
        else { value.addProperty("method", method); value.add("argument", JSON.toJsonTree(argument)); }
        return value;
    }
    private static UiView view(String document, String title) {
        var table = new UiNode("table", UiNode.Kind.TABLE_VIEW, "Results", "", true, true, false, 0, 100, List.of(),
                List.of(new UiNode.Column("name", "Name", true)), List.of(new UiNode.Row("row", Map.of("name", "Result"))), List.of());
        var command = new UiCommand("toggle", UiCommand.Kind.TOGGLE, "", "check", "", UiCommand.MenuAnchor.PLUGINS,
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.TOOLBAR, PluginContributions.Location.RIBBON, PluginContributions.Location.PALETTE),
                new UiCommand.State(true, true, false, "Toggle", "Toggle results"));
        var radio = new UiCommand("option", UiCommand.Kind.RADIO, "mode", "search", "", UiCommand.MenuAnchor.EDIT,
                Set.of(PluginContributions.Location.MENU, PluginContributions.Location.CONTEXT_MENU,
                        PluginContributions.Location.TOOLBAR),
                new UiCommand.State(true, true, false, "Option", "Choose mode"));
        var refresh = new UiCommand("refresh", UiCommand.Kind.ACTION, "", "refresh", "", UiCommand.MenuAnchor.PLUGINS,
                Set.of(PluginContributions.Location.TOOLBAR), new UiCommand.State(true, true, false, "Refresh", "Update"));
        var root = new UiNode("root", UiNode.Kind.VBOX, "", "", true, true, false, 0, 100,
                List.of(), List.of(), List.of(), List.of(UiNode.leaf("filter", UiNode.Kind.TEXT_FIELD, "Filter", ""), table,
                        UiNode.leaf("network", UiNode.Kind.NETWORK_BUTTON, "Network", "")));
        return new UiView(document, "results", title, UiView.Dock.RIGHT, true, root, List.of(command, radio, refresh),
                List.of(new StatusBarContribution("status", "Ready", "info", "Ready", "toggle")));
    }
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream runnerOutput = new PipedOutputStream();
        private final Thread runner;
        Transport(AtomicInteger clicks, AtomicInteger requests, String title, List<String> callbacks) throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    var activation = JsonFrames.read(runnerInput).getAsJsonObject();
                    JsonFrames.write(runnerOutput, message(activation.get("id").getAsLong(), "result",
                            new PluginContributions(List.of(new PluginContributions.Command("tools", "Tools",
                                    Set.of(PluginContributions.Location.MENU, PluginContributions.Location.RIBBON))))));
                    long service = 0;
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject();
                        if (request.get("method").getAsString().equals("field.refresh")) {
                            var refresh = JSON.fromJson(request.get("argument"), DocumentModelV2.RefreshRequest.class);
                            callbacks.add("field=" + refresh.field().name());
                            JsonFrames.write(runnerOutput, message(request.get("id").getAsLong(), "result", "updated"));
                            continue;
                        }
                        if (request.get("method").getAsString().equals("execute")) {
                            callbacks.add("execute");
                            var command = JSON.fromJson(request.get("argument"), PluginCommand.class);
                            var right = view(command.documentId(), title);
                            var bottomView = new UiView(right.documentId(), "bottom-results", right.title(), UiView.Dock.BOTTOM,
                                    true, right.root(), List.of(), right.status());
                            JsonFrames.write(runnerOutput, message(++service, "ui.panels", right));
                            assertFalse(JsonFrames.read(runnerInput).getAsJsonObject().has("failed"));
                            JsonFrames.write(runnerOutput, message(++service, "ui.panels", bottomView));
                            assertFalse(JsonFrames.read(runnerInput).getAsJsonObject().has("failed"));
                        } else if (request.get("method").getAsString().equals("ui.event")) {
                            var event = JSON.fromJson(request.get("argument"), UiEvent.class);
                            callbacks.add(event.controlId() + "=" + event.values().getOrDefault("filter", ""));
                            clicks.incrementAndGet();
                        }
                        else if (request.get("method").getAsString().equals("ui.show")) requests.incrementAndGet();
                        JsonFrames.write(runnerOutput, message(request.get("id").getAsLong(), "result", true));
                    }
                } catch (IOException closed) { /* Host closes pipes on revocation. */ }
            }, "plugin-tools-fixture"); runner.setDaemon(true); runner.start();
        }
        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() { try { hostInput.close(); hostOutput.close(); runnerInput.close(); runnerOutput.close(); } catch (IOException closed) { } runner.interrupt(); }
    }
}
