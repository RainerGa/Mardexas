/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import javafx.scene.Scene;
import javafx.scene.control.Menu;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.*;
import static org.junit.jupiter.api.Assertions.*;

/** Exercises real editor registrations through a shared broker and an adversarial transport. */
class EditorPluginMultiEditorTest {
    @TempDir Path temporary;
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(ints = {1, 2})
    void independentPermissionsPauseAndDisposalAcrossTwoEditors(int apiVersion) throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var permissions = Set.of("commands", "document.read", "document.edit");
        var policy = new PluginPolicy(Map.of("publisher", keys.getPublic()), Set.of("example.shared"), Set.of(), permissions);
        var manifest = new PluginManifest("example.shared", "1", apiVersion, "publisher", PluginPerformanceFixture.class.getName(), permissions);
        byte[] jar;
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new JarEntry(name));
            try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) {
                Objects.requireNonNull(input).transferTo(output);
            }
            output.closeEntry(); output.finish(); jar = bytes.toByteArray();
        }
        Path archive = temporary.resolve("shared.mpx");
        Files.write(archive, PluginPackager.sign(JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8), jar, keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
        var launches = new AtomicInteger();
        var denied = new AtomicInteger();
        try (var registry = new PluginRegistry(store, policy, verified -> {
            launches.incrementAndGet(); return new Transport(denied, apiVersion);
        }, event -> { }, Duration.ofSeconds(3))) {
            var editors = FxTestUtil.callAndWait(() -> List.of(new MarkdownEditor(), new MarkdownEditor()));
            var stage = FxTestUtil.callAndWait(() -> {
                var window = new Stage();
                window.setScene(new Scene(new HBox(editors.getFirst().getControl(), editors.getLast().getControl()), 1000, 500));
                window.show(); return window;
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                editors.getFirst().replaceDocument(new com.gluonhq.richtextarea.model.Document("first"));
                editors.getLast().replaceDocument(new com.gluonhq.richtextarea.model.Document("second"));
            });
            var first = FxTestUtil.callAndWait(() -> new EditorPlugins(editors.getFirst(), registry, permissions));
            var second = FxTestUtil.callAndWait(() -> new EditorPlugins(editors.getLast(), registry, permissions));
            try {
                var handle = FxTestUtil.callAndWait(() -> first.enable("example.shared")).toCompletableFuture().get(5, TimeUnit.SECONDS);
                assertSame(handle, FxTestUtil.callAndWait(() -> second.enable("example.shared", Set.of("commands", "document.read"))).toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertEquals(1, launches.get());
                var errors = new java.util.ArrayList<Throwable>();
                FxTestUtil.runAndWait(() -> {
                    assertTrue(first.hasRegistration("example.shared"));
                    assertTrue(first.isEnabled("example.shared"));
                    assertSame(handle, first.enable("example.shared").toCompletableFuture().join());
                    assertTrue(first.enable("example.shared", Set.of("commands")).toCompletableFuture().isCompletedExceptionally());
                    assertThrows(IllegalArgumentException.class, () -> second.enable("example.shared", Set.of("settings")));
                    assertTrue(first.execute("missing", "append").toCompletableFuture().isCompletedExceptionally());
                    first.setErrorHandler(errors::add);
                    first.pause("example.shared");
                    first.getContextMenu().getItems().getFirst().fire();
                });
                GuiTestSupport.awaitCondition(() -> errors.size() == 1, "Paused command rejected");
                FxTestUtil.runAndWait(() -> {
                    assertEquals("first", editors.getFirst().getDocumentSnapshot().getText());
                    assertFalse(first.getContextMenu().getItems().getFirst().isDisable());
                    first.resume("example.shared");
                    ((javafx.scene.control.Button) first.getToolBar().getItems().getFirst()).fire();
                    assertTrue(first.getContextMenu().getItems().getFirst().isDisable());
                });
                GuiTestSupport.awaitCondition(() -> editors.getFirst().getDocumentSnapshot().getText().equals("first!")
                        && !first.getContextMenu().getItems().getFirst().isDisable(), "Toolbar command completed");
                FxTestUtil.runAndWait(() -> command(first));
                GuiTestSupport.awaitCondition(() -> editors.getFirst().getDocumentSnapshot().getText().equals("first!!") && !handle.isBusy(),
                        "The command must mutate its own editor");
                FxTestUtil.runAndWait(() -> {
                    assertEquals("second", editors.getLast().getDocumentSnapshot().getText());
                    first.pause("example.shared");
                    command(second);
                });
                GuiTestSupport.awaitCondition(() -> denied.get() == 1 && !handle.isBusy(), "The second editor must retain its own denied edit capability");
                if (apiVersion == 2) {
                    var firstMenu = FxTestUtil.callAndWait(() -> first.getMenu().getItems().getFirst());
                    var secondMenu = FxTestUtil.callAndWait(() -> second.getMenu().getItems().getFirst());
                    handle.restart().toCompletableFuture().get(5, TimeUnit.SECONDS);
                    assertEquals(2, launches.get());
                    FxTestUtil.runAndWait(() -> {
                        assertSame(firstMenu, first.getMenu().getItems().getFirst());
                        assertSame(secondMenu, second.getMenu().getItems().getFirst());
                    });
                }
                FxTestUtil.runAndWait(() -> {
                    assertEquals("second", editors.getLast().getDocumentSnapshot().getText());
                    first.close();
                    assertEquals(1, ((Menu)second.getMenu().getItems().getFirst()).getItems().size());
                    command(second);
                });
                GuiTestSupport.awaitCondition(() -> denied.get() == 2 && !handle.isBusy(), "Closing the first editor must retain the second registration");
                assertFalse(handle.isStopped());
                FxTestUtil.runAndWait(second::close);
                handle.termination().toCompletableFuture().get(3, TimeUnit.SECONDS);
            } finally { FxTestUtil.runAndWait(() -> { first.close(); second.close(); stage.hide(); }); }
        }
    }

    private static void command(EditorPlugins plugins) {
        ((Menu)plugins.getMenu().getItems().getFirst()).getItems().getFirst().fire();
    }

    private static JsonObject message(long id, String name, Object value) {
        var message = new JsonObject(); message.addProperty("id", id);
        if (name.equals("result")) message.add("result", JSON.toJsonTree(value));
        else { message.addProperty("method", name); message.add("argument", JSON.toJsonTree(value)); }
        return message;
    }

    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream runnerOutput = new PipedOutputStream();
        private final Thread runner;
        Transport(AtomicInteger denied, int apiVersion) throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    var activate = JsonFrames.read(runnerInput).getAsJsonObject();
                    if (apiVersion == 2) {
                        var capabilities = activate.getAsJsonObject("argument");
                        assertEquals(2, capabilities.get("apiVersion").getAsInt());
                        assertEquals(Set.of("commands", "document.read", "document.edit"),
                                JSON.fromJson(capabilities, HostCapabilities.class).permissions());
                    } else assertTrue(activate.get("argument").isJsonNull());
                    long activation = activate.get("id").getAsLong();
                    JsonFrames.write(runnerOutput, message(activation, "result", new PluginContributions(List.of(
                            new PluginContributions.Command("append", "Append", Set.of(PluginContributions.Location.MENU,
                                    PluginContributions.Location.CONTEXT_MENU, PluginContributions.Location.TOOLBAR))))));
                    long service = 0;
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject();
                        var command = JSON.fromJson(request.get("argument"), PluginCommand.class);
                        JsonFrames.write(runnerOutput, message(++service, "document.read", command.documentId()));
                        var snapshot = JSON.fromJson(JsonFrames.read(runnerInput).getAsJsonObject().get("result"), DocumentSnapshot.class);
                        JsonFrames.write(runnerOutput, message(++service, "document.edit", new DocumentEdit(snapshot.documentId(), snapshot.revision(),
                                List.of(new TextEdit(snapshot.text().length(), snapshot.text().length(), "!")))));
                        if (JsonFrames.read(runnerInput).getAsJsonObject().has("failed")) denied.incrementAndGet();
                        JsonFrames.write(runnerOutput, message(request.get("id").getAsLong(), "result", true));
                    }
                } catch (Exception ignored) { /* Host assertions verify every observable outcome. */ }
            }, "multi-editor-transport");
            runner.setDaemon(true); runner.start();
        }
        @Override public InputStream input() { return hostInput; }
        @Override public OutputStream output() { return hostOutput; }
        @Override public void close() {
            for (var stream : List.<Closeable>of(hostInput, hostOutput, runnerInput, runnerOutput)) {
                try { stream.close(); } catch (IOException ignored) { }
            }
            runner.interrupt();
        }
    }
}
