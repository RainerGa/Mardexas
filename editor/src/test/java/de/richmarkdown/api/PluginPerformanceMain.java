/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.ui.EditorWindow;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Standalone full-window acceptance workload. Run serially using scripts/benchmark-plugins.py. */
public final class PluginPerformanceMain {
    private PluginPerformanceMain() { }
    private static EditorWindow window;
    private static EditorPlugins plugins;
    private static PluginRegistry registry;
    private static Path temporary;
    private static CompletableFuture<?> overloaded;

    /** Modes baseline/disabled do not initialize plugin services; enabled/overload use the installed OS sandbox. */
    public static void main(String[] args) throws Exception {
        if (args.length != 2 || !Set.of("baseline", "disabled", "enabled", "overload").contains(args[0])) {
            throw new IllegalArgumentException("Expected mode and output CSV");
        }
        int code = 0;
        try {
            FxTestUtil.startToolkit();
            FxTestUtil.runAndWait(() -> { window = new EditorWindow(); window.show(); window.getEditor().setMarkdown(
                    "# Plugin performance\n\n" + "A paragraph with **bold** and *italic* text.\n\n".repeat(200)); });
            settle();
            if (args[0].equals("enabled") || args[0].equals("overload")) activate(args[0].equals("overload"));
            var samples = new ArrayList<String>(); samples.add("metric,sample,milliseconds");
            // Warm the actual editor's key, formatting and scrolling paths before measurement.
            int before = FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText().length());
            for (int index = 0; index < 30; index++) input(null, index);
            for (int index = 0; index < 100; index++) input(samples, index);
            int after = FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText().length());
            if (after != before + 130) throw new AssertionError("Typed input was not applied exactly once");
            for (int index = 0; index < 24; index++) {
                final int offset = index;
                double elapsed = throughLayout(() -> {
                    window.getEditor().getControl().getActionFactory().selectAll().execute(new javafx.event.ActionEvent());
                    window.getEditor().toggleBold();
                });
                samples.add("format_to_layout," + offset + "," + elapsed);
            }
            // Page traversal uses the actual editor command and virtualized control.
            for (int index = 0; index < 60; index++) {
                final boolean down = index % 2 == 0;
                double elapsed = throughLayout(() -> Event.fireEvent(window.getEditor().getControl(), new KeyEvent(
                        KeyEvent.KEY_PRESSED, "", "", down ? KeyCode.PAGE_DOWN : KeyCode.PAGE_UP, false, false, false, false)));
                samples.add("page_to_layout," + index + "," + elapsed);
            }
            FxTestUtil.runAndWait(() -> {
                String text = window.getEditor().getDocumentSnapshot().getText();
                if (!text.contains("Plugin performance") || text.length() < 8000) throw new AssertionError("Document lost");
            });
            if (args[0].equals("overload") && (overloaded == null || overloaded.isDone())) {
                throw new AssertionError("Overload must remain active throughout the measured workload");
            }
            Files.write(Path.of(args[1]), samples, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Throwable failure) { failure.printStackTrace(); code = 1; }
        finally {
            if (window != null) FxTestUtil.runAndWait(() -> { if (plugins != null) plugins.close(); window.close(); });
            if (registry != null) registry.close();
            if (temporary != null) try (var paths = Files.walk(temporary)) {
                for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
            Platform.exit();
        }
        System.exit(code);
    }

    private static void activate(boolean overload) throws Exception {
        temporary = Files.createTempDirectory("mardexas-plugin-benchmark-");
        var pair = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var permissions = Set.of("commands", "input.rules", "document.events");
        var policy = new PluginPolicy(java.util.Map.of("benchmark-publisher", pair.getPublic()),
                Set.of("benchmark.fixture"), Set.of(), permissions);
        byte[] jar;
        try (var bytes = new java.io.ByteArrayOutputStream(); var output = new java.util.jar.JarOutputStream(bytes)) {
            String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
            output.putNextEntry(new java.util.jar.JarEntry(name));
            try (var input = PluginPerformanceFixture.class.getClassLoader().getResourceAsStream(name)) {
                if (input == null) throw new IllegalStateException("Benchmark fixture missing");
                input.transferTo(output);
            }
            output.closeEntry(); output.finish(); jar = bytes.toByteArray();
        }
        String manifest = """
                {"id":"benchmark.fixture","version":"1","apiVersion":1,"publisher":"benchmark-publisher",
                "entryPoint":"de.richmarkdown.api.PluginPerformanceFixture","permissions":["commands","input.rules","document.events"]}
                """;
        Path archive = temporary.resolve("fixture.mpx");
        Files.write(archive, PluginPackager.sign(manifest.getBytes(java.nio.charset.StandardCharsets.UTF_8), jar, pair.getPrivate()));
        var store = new PluginStore(temporary.resolve("packages")); store.install(archive, policy);
        registry = new PluginRegistry(store, policy, SandboxLaunchers.fromInstallation(temporary.resolve("runtime")),
                event -> { }, java.time.Duration.ofSeconds(30));
        plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, permissions));
        var handle = FxTestUtil.callAndWait(() -> plugins.enable("benchmark.fixture")).toCompletableFuture().get(30, TimeUnit.SECONDS);
        if (overload) {
            // Wait until the initial OPENED notification is no longer competing for the operation slot.
            while (handle.isBusy()) Thread.sleep(5);
            overloaded = FxTestUtil.callAndWait(() -> plugins.execute("benchmark.fixture", "overload")).toCompletableFuture();
            if (overloaded.isCompletedExceptionally()) overloaded.join();
        }
    }

    private static void input(List<String> samples, int index) throws Exception {
        final double[] handler = new double[1];
        double elapsed = throughLayout(() -> {
            long start = System.nanoTime();
            Event.fireEvent(window.getEditor().getControl(), new KeyEvent(KeyEvent.KEY_TYPED, "a", "", KeyCode.UNDEFINED,
                    false, false, false, false));
            handler[0] = (System.nanoTime() - start) / 1e6;
        });
        if (samples != null) {
            samples.add("input_to_layout," + index + "," + elapsed);
            samples.add("input_fx," + index + "," + handler[0]);
        }
    }

    private static void settle() { for (int index = 0; index < 4; index++) FxTestUtil.runAndWait(() -> { }); }
    private static double throughLayout(Runnable operation) throws Exception {
        var result = new CompletableFuture<Double>(); long start = System.nanoTime();
        Platform.runLater(() -> {
            try {
                operation.run();
                Platform.runLater(() -> Platform.runLater(() -> {
                    var scene = window.getScene();
                    Runnable[] listener = new Runnable[1];
                    listener[0] = () -> { scene.removePostLayoutPulseListener(listener[0]); result.complete((System.nanoTime() - start) / 1e6); };
                    scene.addPostLayoutPulseListener(listener[0]); Platform.requestNextPulse();
                }));
            } catch (Throwable failure) { result.completeExceptionally(failure); }
        });
        return result.get(30, TimeUnit.SECONDS);
    }
}
