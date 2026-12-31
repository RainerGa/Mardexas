/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import javafx.scene.Scene;
import javafx.scene.control.Menu;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginSettingsTest {
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void hostConsentControlsSettingsMenuAndRevocationClosesTheActiveForm() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("publisher", keys.getPublic()), Set.of("example.settings"), Set.of(), Set.of("settings"));
        var json = new GsonBuilder().serializeNulls().create();
        var manifest = new PluginManifest("example.settings", "1", 1, "publisher", PluginPerformanceFixture.class.getName(), Set.of("settings"));
        byte[] jar;
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(name));
            try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) {
                java.util.Objects.requireNonNull(input).transferTo(output);
            }
            output.closeEntry(); output.finish(); jar = bytes.toByteArray();
        }
        Path archive = temporary.resolve("settings.mpx");
        Files.write(archive, PluginPackager.sign(json.toJson(manifest).getBytes(StandardCharsets.UTF_8), jar, keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
        var schema = new PluginSettings.Schema(List.of(new PluginSettings.Field("count", "Count", PluginSettings.Type.INTEGER,
                "2", 1L, 10L, List.of())));
        var response = new JsonObject(); response.addProperty("id", 1);
        response.add("result", json.toJsonTree(new PluginContributions(List.of(), List.of(), schema)));
        var bytes = new ByteArrayOutputStream(); JsonFrames.write(bytes, response);
        byte[] frame = bytes.toByteArray();
        try (var registry = new PluginRegistry(store, policy, verified -> new SandboxProcess() {
            private final InputStream input = new ByteArrayInputStream(frame);
            private final OutputStream output = OutputStream.nullOutputStream();
            @Override public InputStream input() { return input; }
            @Override public OutputStream output() { return output; }
            @Override public void close() { /* In-memory host transport owns no native process. */ }
        }, event -> { }, Duration.ofSeconds(2))) {
            Stage stage = FxTestUtil.callAndWait(() -> {
                var window = new Stage(); window.setScene(new Scene(new javafx.scene.layout.StackPane(), 600, 400)); window.show(); return window;
            });
            var editor = FxTestUtil.callAndWait(MarkdownEditor::new);
            var plugins = FxTestUtil.callAndWait(() -> {
                stage.getScene().setRoot(new javafx.scene.layout.StackPane(editor.getControl()));
                assertThrows(IllegalArgumentException.class, () -> new EditorPlugins(editor, registry, Set.of("unknown")));
                return new EditorPlugins(editor, registry, Set.of("settings"));
            });
            try {
                var firstHandle = FxTestUtil.callAndWait(() -> plugins.enable("example.settings")).toCompletableFuture().get(5, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    assertTrue(plugins.hasSettings("example.settings"));
                    assertFalse(plugins.hasSettings("example.missing"));
                    plugins.showSettings("example.missing", stage);
                    Menu menu = (Menu)plugins.getMenu().getItems().getFirst();
                    assertTrue(menu.isVisible()); assertEquals(1, menu.getItems().size()); menu.getItems().getFirst().fire();
                    plugins.showSettings("example.settings", stage);
                    assertEquals(1, Window.getWindows().stream().filter(Window::isShowing)
                            .filter(window -> window.getScene().lookup("#plugin-setting-count") != null).count());
                });
                // Reading runs on the registry executor; wait for the actual loaded control.
                de.richmarkdown.GuiTestSupport.awaitCondition(() -> Window.getWindows().stream().anyMatch(window -> {
                    var node = window.getScene().lookup("#plugin-setting-count");
                    return node instanceof TextField text && text.getText().equals("2");
                }), "Settings form must load from the broker");
                Window form = FxTestUtil.callAndWait(() -> Window.getWindows().stream()
                        .filter(window -> window.getScene().lookup("#plugin-setting-count") != null).findFirst().orElseThrow());
                FxTestUtil.runAndWait(() -> { plugins.disable("example.settings"); assertFalse(form.isShowing()); });
                firstHandle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
                var denied = FxTestUtil.callAndWait(() -> new EditorPlugins(editor, registry, Set.of()));
                try {
                    var handle = FxTestUtil.callAndWait(() -> denied.enable("example.settings")).toCompletableFuture().get(5, TimeUnit.SECONDS);
                    FxTestUtil.runAndWait(() -> {
                        assertFalse(denied.getMenu().getItems().getFirst().isVisible());
                        assertFalse(denied.hasSettings("example.settings"));
                        denied.showSettings("example.settings", stage);
                        assertFalse(Window.getWindows().stream().filter(Window::isShowing)
                                .anyMatch(window -> window.getScene().lookup("#plugin-setting-count") != null));
                    });
                    assertThrows(Exception.class, () -> handle.readSettings().toCompletableFuture().get(2, TimeUnit.SECONDS));
                } finally { FxTestUtil.runAndWait(denied::close); }
            } finally { FxTestUtil.runAndWait(() -> { plugins.close(); stage.hide(); }); }
        }
    }
}
