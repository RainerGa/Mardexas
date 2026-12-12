/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.jar.*;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** A separately signed SDK-only reference plugin runs through the installed OS sandbox. */
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class ChecklistPluginV2Test {
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @Test void referencePublishesChecklistToolsRendersAndCreatesWorkspaceResult() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var grants = ChecklistPluginV2.PERMISSIONS;
        var policy = new PluginPolicy(Map.of("example", keys.getPublic()), Set.of("example.checklist"), Set.of(), grants);
        var manifest = new PluginManifest("example.checklist", "2", 2, "example", ChecklistPluginV2.class.getName(), grants);
        var bytes = new ByteArrayOutputStream();
        String resource = ChecklistPluginV2.class.getName().replace('.', '/') + ".class";
        try (var jar = new JarOutputStream(bytes); var input = ChecklistPluginV2.class.getResourceAsStream("/" + resource)) {
            jar.putNextEntry(new JarEntry(resource)); Objects.requireNonNull(input).transferTo(jar); jar.closeEntry();
        }
        Path archive = temporary.resolve("reference.mpx");
        Files.write(archive, PluginPackager.sign(new com.google.gson.Gson().toJson(manifest).getBytes(StandardCharsets.UTF_8), bytes.toByteArray(), keys.getPrivate()));
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
        try (var registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(temporary.resolve("runtime")), event -> { }, Duration.ofSeconds(15))) {
            var stage = FxTestUtil.callAndWait(Stage::new);
            var hosts = FxTestUtil.callAndWait(() -> new PluginHostDemo.Hosts(stage, registry, grants, true));
            try {
                FxTestUtil.runAndWait(() -> { stage.show(); hosts.window.getEditor().replaceDocument(new Document("- [ ] First task\nSecond paragraph")); });
                GuiTestSupport.pulses();
                var registration = hosts.registrations.getLast();
                var handle = FxTestUtil.callAndWait(() -> registration.enable("example.checklist")).toCompletableFuture().get(25, TimeUnit.SECONDS);
                FxTestUtil.callAndWait(() -> registration.execute("example.checklist", "checklist")).toCompletableFuture().get(20, TimeUnit.SECONDS);
                FxTestUtil.runAndWait(() -> {
                    assertEquals(1, registration.getSidePanel().getChildren().size());
                    assertEquals(1, hosts.window.getStatusBar().lookupAll(".rme-plugin-status").size());
                });
                GuiTestSupport.pulses();
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.CheckBox)hosts.window.getEditor().getControl().lookup("#plugin-widget-first")).fire());
                until(() -> hosts.window.getEditor().getDocumentSnapshot().getText().startsWith("- [x]") && !handle.isBusy());
                var dialogOperation = FxTestUtil.callAndWait(() -> registration.execute("example.checklist", "dialog"));
                until(() -> dialog("Checklist note") != null);
                FxTestUtil.runAndWait(() -> {
                    var root = dialog("Checklist note").getScene().getRoot();
                    ((javafx.scene.control.TextField)root.lookup(".text-field")).setText("Reviewed");
                    var pane = (javafx.scene.control.DialogPane)root;
                    var apply = pane.getButtonTypes().stream().filter(button -> button.getText().equals("Apply")).findFirst().orElseThrow();
                    ((javafx.scene.control.Button)pane.lookupButton(apply)).fire();
                });
                dialogOperation.toCompletableFuture().get(15, TimeUnit.SECONDS);
                FxTestUtil.callAndWait(() -> registration.execute("example.checklist", "preview")).toCompletableFuture().get(15, TimeUnit.SECONDS);
                until(() -> dialog("Checklist preview") != null);
                FxTestUtil.runAndWait(() -> ((javafx.scene.control.CheckBox)dialog("Checklist preview").getScene().getRoot().lookup(".check-box")).fire());
                until(() -> hosts.window.getEditor().getDocumentSnapshot().getText().startsWith("- [ ]") && !handle.isBusy());
                FxTestUtil.runAndWait(() -> dialog("Checklist preview").hide());
                var output = FxTestUtil.callAndWait(() -> registration.rendering().renderV2("example.checklist", "checklist", PluginRenderers.Kind.PREVIEW)).toCompletableFuture().get(20, TimeUnit.SECONDS);
                assertEquals("example.checklist", output.pluginId()); assertTrue(output.document().getText().contains("First task"));
                String before = FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText());
                assertTrue(FxTestUtil.callAndWait(() -> registration.rendering().applyMarkdownV2("example.checklist", "markdown")).toCompletableFuture().get(20, TimeUnit.SECONDS));
                GuiTestSupport.pulses();
                String renderedText = FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText());
                assertTrue(renderedText.startsWith("☐"), renderedText);
                FxTestUtil.runAndWait(() -> hosts.window.getEditor().getControl().getActionFactory().undo().execute(null));
                GuiTestSupport.pulses();
                assertEquals(before, FxTestUtil.callAndWait(() -> hosts.window.getEditor().getDocumentSnapshot().getText()));
                FxTestUtil.callAndWait(() -> registration.execute("example.checklist", "workspace")).toCompletableFuture().get(20, TimeUnit.SECONDS);
                GuiTestSupport.pulses();
                FxTestUtil.runAndWait(() -> {
                    assertEquals(2, hosts.workspace.openDocuments().size());
                    assertTrue(hosts.workspace.activeDocument().getEditor().getDocumentSnapshot().getText().startsWith("Workspace report"));
                });
                FxTestUtil.runAndWait(() -> registration.disable("example.checklist"));
                handle.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
            } finally { FxTestUtil.runAndWait(() -> { hosts.close(); stage.hide(); }); }
        }
    }
    private static Stage dialog(String title) {
        return javafx.stage.Window.getWindows().stream().filter(Stage.class::isInstance).map(Stage.class::cast)
                .filter(stage -> stage.isShowing() && title.equals(stage.getTitle())).findFirst().orElse(null);
    }
    private static void until(java.util.function.BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!FxTestUtil.callAndWait(condition::getAsBoolean) && System.nanoTime() < deadline) Thread.sleep(20);
        assertTrue(FxTestUtil.callAndWait(condition::getAsBoolean));
    }

}
