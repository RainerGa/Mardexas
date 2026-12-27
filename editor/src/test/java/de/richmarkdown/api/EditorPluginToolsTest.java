/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.*;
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
        try (var registry = new PluginRegistry(store, policy, verified -> new Transport(clicks, verified.manifest().id().equals("example.tools") ? "Results" : "Other"), event -> { }, Duration.ofSeconds(5))) {
            var window = FxTestUtil.callAndWait(EditorWindow::new);
            var center = FxTestUtil.callAndWait(() -> window.getEditorRoot().getCenter());
            var bottom = FxTestUtil.callAndWait(() -> window.getEditorRoot().getBottom());
            var plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, grants));
            try {
                FxTestUtil.runAndWait(() -> {
                    assertSame(center, window.getEditorRoot().getCenter());
                    assertSame(bottom, window.getEditorRoot().getBottom());
                    window.show();
                }); GuiTestSupport.pulses();
                var handle = FxTestUtil.callAndWait(() -> plugins.enable("example.tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.callAndWait(() -> plugins.execute("example.tools", "tools")).toCompletableFuture().get(8, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    assertEquals(1, plugins.getSidePanel().getChildren().size());
                    assertNotSame(bottom, window.getEditorRoot().getBottom());
                    assertSame(window.getEditorRoot().getBottom(), bottom.getParent());
                    assertEquals(2, window.getStatusBar().lookupAll(".rme-plugin-status").size());
                    var toggle = (ToggleButton)plugins.getToolBar().getItems().getFirst(); assertFalse(toggle.isSelected()); toggle.fire();
                });
                GuiTestSupport.awaitCondition(() -> clicks.get() == 1 && !handle.isBusy(), "UI callback must finish");
                FxTestUtil.runAndWait(() -> {
                    var toggle = (ToggleButton)plugins.getToolBar().getItems().getFirst(); assertTrue(toggle.isSelected());
                    var item = (CheckMenuItem)plugins.getMenu().getItems().stream().filter(CheckMenuItem.class::isInstance).findFirst().orElseThrow(); assertTrue(item.isSelected());
                    assertTrue(window.getCommandRegistry().ids().contains("plugin.example.tools/ui/results/toggle"));
                    assertTrue(window.getCommandSurface().getRibbon().getTabs().getTabs().stream().anyMatch(tab -> tab.getText().equals("Toggle")));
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
        return new UiView(document, "results", title, UiView.Dock.RIGHT, true, table, List.of(command),
                List.of(new StatusBarContribution("status", "Ready", "info", "Ready", "toggle")));
    }
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream runnerOutput = new PipedOutputStream();
        private final Thread runner;
        Transport(AtomicInteger clicks, String title) throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    var activation = JsonFrames.read(runnerInput).getAsJsonObject();
                    JsonFrames.write(runnerOutput, message(activation.get("id").getAsLong(), "result", new PluginContributions(List.of(new PluginContributions.Command("tools", "Tools", Set.of(PluginContributions.Location.MENU))))));
                    long service = 0;
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject();
                        if (request.get("method").getAsString().equals("execute")) {
                            var command = JSON.fromJson(request.get("argument"), PluginCommand.class);
                            var right = view(command.documentId(), title);
                            var bottomView = new UiView(right.documentId(), "bottom-results", right.title(), UiView.Dock.BOTTOM,
                                    true, right.root(), List.of(), right.status());
                            JsonFrames.write(runnerOutput, message(++service, "ui.panels", right));
                            assertFalse(JsonFrames.read(runnerInput).getAsJsonObject().has("failed"));
                            JsonFrames.write(runnerOutput, message(++service, "ui.panels", bottomView));
                            assertFalse(JsonFrames.read(runnerInput).getAsJsonObject().has("failed"));
                        } else if (request.get("method").getAsString().equals("ui.event")) clicks.incrementAndGet();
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
