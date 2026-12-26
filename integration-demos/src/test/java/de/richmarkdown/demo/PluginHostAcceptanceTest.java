/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.api.EditorPane;
import de.richmarkdown.api.EditorPlugins;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** Shown Linux hosts, actual isolated bytecode, large-document integrity and package/schema transitions. */
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PluginHostAcceptanceTest {
    private static final String ID = "example.host-acceptance";
    private static final Set<String> GRANTS = Set.of("commands", "document.read", "document.edit", "views", "settings");
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void largeUnicodeDocumentsSurviveCompleteRangeReadsEditsUndoAndEightShownHostReplacements() throws Exception {
        try (var environment = new Environment()) {
            var shared = await(FxTestUtil.callAndWait(() -> environment.hosts.enable(ID))).getFirst();
            var errors = new AtomicInteger();
            for (int cycle = 0; cycle < 8; cycle++) {
                boolean readOnly = cycle % 3 == 0;
                String prefix = ("scope-" + cycle + "\n" + ("a".repeat(1023) + "\n").repeat(64)).substring(0, 65535);
                String text = prefix + "😀\n" + ("Grüße 日本語 " + "x".repeat(1009) + "\n").repeat(1000);
                assertTrue(text.length() > 1_000_000);
                String expected = "SHA256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
                EditorPane.Presentation presentation = cycle % 2 == 0 ? EditorPane.Presentation.CLASSIC : EditorPane.Presentation.RIBBON;
                try (var host = new ShownHost(environment.registry, presentation, readOnly, GRANTS)) {
                    FxTestUtil.runAndWait(() -> {
                        host.pane.setReadOnly(false);
                        host.pane.getEditor().replaceDocument(new Document(text));
                        host.pane.setReadOnly(readOnly);
                        host.plugins.setErrorHandler(failure -> errors.incrementAndGet());
                    });
                    var handle = await(FxTestUtil.callAndWait(() -> host.plugins.enable(ID)));
                    assertSame(shared, handle); assertEquals(1, environment.launches.get());
                    FxTestUtil.runAndWait(() -> fire(host.plugins, "hash"));
                    until(() -> panel(host.plugins).equals(expected) && !shared.isBusy());
                    assertEquals(text, FxTestUtil.callAndWait(() -> host.pane.getEditor().getDocumentSnapshot().getText()));
                    FxTestUtil.runAndWait(() -> fire(host.plugins, readOnly ? "deny-write" : "append"));
                    until(() -> !shared.isBusy());
                    if (!readOnly) {
                        assertEquals(text + "!", FxTestUtil.callAndWait(() -> host.pane.getEditor().getDocumentSnapshot().getText()));
                        FxTestUtil.runAndWait(() -> host.pane.getEditor().getControl().getActionFactory().undo().execute(null));
                        GuiTestSupport.pulses();
                    }
                    assertEquals(text, FxTestUtil.callAndWait(() -> host.pane.getEditor().getDocumentSnapshot().getText()));
                    assertFalse(shared.isStopped()); assertEquals(0, errors.get());
                }
                assertFalse(shared.isStopped(), "The three anchor scopes must retain their shared process");
                var anchor = environment.hosts.registrations.getLast();
                FxTestUtil.runAndWait(() -> fire(anchor, "settings"));
                until(() -> panel(anchor).equals("{count=2}") && !shared.isBusy());
            }
            FxTestUtil.runAndWait(environment.hosts::close);
            await(shared.termination()); assertTrue(shared.isStopped()); assertEquals(1, environment.launches.get());
        }
    }

    @Test void realPackageUpgradeResolvesSchemasWithoutRewritingStorageAndKeepsSettingsConsentDocumentLocal() throws Exception {
        try (var environment = new Environment(); var denied = new ShownHost(environment.registry,
                EditorPane.Presentation.EDITOR_ONLY, false, Set.of("commands", "document.read", "views"))) {
            var first = await(FxTestUtil.callAndWait(() -> environment.hosts.enable(ID))).getFirst();
            assertSame(first, await(FxTestUtil.callAndWait(() -> denied.plugins.enable(ID))));
            var initial = await(first.readSettings()); assertEquals(Map.of("count", "2"), initial.values());
            var stored = await(first.writeSettings(new PluginSettings.Update(initial.revision(), Map.of("count", "7"))));
            assertEquals(1, stored.revision());
            FxTestUtil.runAndWait(() -> fire(denied.plugins, "settings"));
            until(() -> panel(denied.plugins).equals("SETTINGS_DENIED") && !first.isBusy());
            assertEquals(stored, await(first.readSettings()));

            Path upgrade = signedArchive("2", HostSettingsUpgradeFixture.class, environment.keys);
            await(environment.registry.install(upgrade)); await(first.termination());
            var second = await(FxTestUtil.callAndWait(() -> environment.hosts.enable(ID))).getFirst();
            assertNotSame(first, second); assertEquals(2, environment.launches.get());
            var migrated = await(second.readSettings());
            assertEquals(stored.revision(), migrated.revision());
            assertEquals(Map.of("count", "false", "caption", "Grüße 日本語"), migrated.values());
            assertThrows(Exception.class, () -> await(second.writeSettings(new PluginSettings.Update(migrated.revision(), Map.of("count", "7")))));
            assertEquals(migrated, await(second.readSettings()));

            await(environment.registry.install(environment.original)); await(second.termination());
            var restored = await(FxTestUtil.callAndWait(() -> environment.hosts.enable(ID))).getFirst();
            assertEquals(3, environment.launches.get());
            assertEquals(stored, await(restored.readSettings()), "Schema reads and invalid writes must preserve the older stored values");
            assertSame(restored, await(FxTestUtil.callAndWait(() -> denied.plugins.enable(ID))));
            FxTestUtil.runAndWait(() -> fire(denied.plugins, "settings"));
            until(() -> panel(denied.plugins).equals("SETTINGS_DENIED") && !restored.isBusy());
            FxTestUtil.runAndWait(() -> { denied.close(); environment.hosts.close(); });
            await(restored.termination());
        }
    }

    private Path signedArchive(String version, Class<? extends Plugin> entryPoint, KeyPair keys) throws Exception {
        byte[] jar;
        try (var bytes = new ByteArrayOutputStream(); var output = new JarOutputStream(bytes)) {
            for (var type : entryPoint == HostStressFixture.class ? List.of(HostStressFixture.class)
                    : List.of(HostStressFixture.class, HostSettingsUpgradeFixture.class)) {
                String name = type.getName().replace('.', '/') + ".class";
                output.putNextEntry(new JarEntry(name));
                try (var input = type.getResourceAsStream("/" + name)) { assertNotNull(input); input.transferTo(output); }
                output.closeEntry();
            }
            output.finish(); jar = bytes.toByteArray();
        }
        var manifest = new PluginManifest(ID, version, PluginApi.VERSION, "acceptance", entryPoint.getName(), GRANTS);
        Path archive = temporary.resolve("version-" + version + ".mpx");
        Files.write(archive, PluginPackager.sign(new com.google.gson.Gson().toJson(manifest).getBytes(StandardCharsets.UTF_8), jar, keys.getPrivate()));
        return archive;
    }

    private final class Environment implements AutoCloseable {
        final KeyPair keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        final Path original = signedArchive("1", HostStressFixture.class, keys);
        final AtomicInteger launches = new AtomicInteger();
        final PluginRegistry registry;
        final Stage stage;
        final PluginHostDemo.Hosts hosts;
        Environment() throws Exception {
            var policy = new PluginPolicy(Map.of("acceptance", keys.getPublic()), Set.of(ID), Set.of(), GRANTS);
            var store = new PluginStore(temporary.resolve("store")); store.install(original, policy);
            var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("runtime"));
            registry = new PluginRegistry(store, policy, verified -> {
                launches.incrementAndGet(); return launcher.launch(verified);
            }, event -> { }, Duration.ofSeconds(25));
            stage = FxTestUtil.callAndWait(Stage::new);
            // Hosts opens its independent window. Show the embedding window in
            // a separate FX action rather than timing two cold CSS passes together.
            hosts = FxTestUtil.callAndWait(() -> new PluginHostDemo.Hosts(stage, registry, GRANTS));
            FxTestUtil.runAndWait(stage::show);
        }
        @Override public void close() {
            try { FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); }
            finally { registry.close(); }
        }
    }

    private static final class ShownHost implements AutoCloseable {
        final Stage stage;
        final EditorPane pane;
        final EditorPlugins plugins;
        private boolean closed;
        ShownHost(PluginRegistry registry, EditorPane.Presentation presentation, boolean readOnly, Set<String> grants) {
            stage = FxTestUtil.callAndWait(Stage::new);
            pane = FxTestUtil.callAndWait(() -> { var result = new EditorPane(presentation); result.setReadOnly(readOnly); return result; });
            var consent = new java.util.HashSet<>(grants); if (readOnly) consent.remove("document.edit");
            plugins = FxTestUtil.callAndWait(() -> new EditorPlugins(pane, registry, consent));
            FxTestUtil.runAndWait(() -> { stage.setScene(new Scene(pane, 1000, 700)); stage.show(); });
        }
        @Override public void close() {
            FxTestUtil.runAndWait(() -> {
                if (closed) return; closed = true;
                plugins.close(); pane.getEditor().getControl().setSkin(null); pane.close(); stage.hide();
            });
        }
    }
    private static void fire(EditorPlugins host, String command) {
        var menu = (Menu) host.getMenu().getItems().getFirst();
        menu.getItems().stream().filter(item -> item.getText().endsWith(" — " + command)).findFirst().orElseThrow().fire();
    }
    private static String panel(EditorPlugins host) {
        if (host.getSidePanel().getChildren().isEmpty()) return "";
        var tabs = (javafx.scene.control.TabPane) host.getSidePanel().getChildren().getFirst();
        var scroll = (javafx.scene.control.ScrollPane) tabs.getSelectionModel().getSelectedItem().getContent();
        var group = (TitledPane) ((VBox) scroll.getContent()).getChildren().getFirst();
        return ((Label) ((VBox) group.getContent()).getChildren().getLast()).getText();
    }
    private static <T> T await(CompletionStage<T> stage) throws Exception {
        return stage.toCompletableFuture().get(30, TimeUnit.SECONDS);
    }
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        while (System.nanoTime() < deadline) {
            if (FxTestUtil.callAndWait(condition::getAsBoolean)) return;
            Thread.sleep(25);
        }
        fail("The isolated plugin did not produce the expected visible host outcome");
    }
}
