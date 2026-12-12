/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.Gson;
import de.richmarkdown.plugins.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginCompatibilityTest {
    @TempDir Path temporary;

    @Test void unsupportedSignedContractsAreRejectedAtInstallationAndBeforeProcessLaunch() throws Exception {
        var fixture = new TestPackages();
        Path directory = temporary.resolve("store");
        var store = new PluginStore(directory);
        Path archive = fixture.write(temporary);
        byte[] installed = Files.readAllBytes(archive);
        store.install(archive, fixture.policy);
        String metadata = PluginWire.JSON.toJson(fixture.manifest);
        var launches = new AtomicInteger();
        var calls = new AtomicInteger();
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            launches.incrementAndGet(); throw new AssertionError("Incompatible plugin launched");
        }, event -> { }, Duration.ofSeconds(2))) {
            PluginContext denied = new PluginContext() {
                @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                    calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError());
                }
                @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                    calls.incrementAndGet(); return CompletableFuture.failedFuture(new AssertionError());
                }
            };
            for (String invalid : List.of(metadata.substring(0, metadata.length() - 1) + ",\"minimumApiRevision\":" + (PluginApi.REVISION + 1) + "}",
                    metadata.replace("\"apiVersion\":1", "\"apiVersion\":3"),
                    metadata.substring(0, metadata.length() - 1) + ",\"maximumApiRevision\":1}")) {
                assertNotEquals(metadata, invalid);
                byte[] signed = fixture.archive(invalid.getBytes(StandardCharsets.UTF_8));
                Files.write(archive, signed);
                assertThrows(IOException.class, () -> store.install(archive, fixture.policy));
                assertArrayEquals(installed, Files.readAllBytes(directory.resolve("test.plugin.mpx")));
                Files.write(directory.resolve("test.plugin.mpx"), signed);
                var failure = assertThrows(java.util.concurrent.ExecutionException.class, () -> registry.start(
                        "test.plugin", Set.of("doc"), denied, () -> { }).toCompletableFuture().get(4, TimeUnit.SECONDS));
                assertInstanceOf(IOException.class, failure.getCause());
                Files.write(directory.resolve("test.plugin.mpx"), installed);
            }
        }
        assertEquals(0, launches.get()); assertEquals(0, calls.get());
    }

    @Test
    @EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
    void separatelyCompiledLegacyPluginRunsWithCurrentSdkAndSandboxWithoutRecompilation() throws Exception {
        byte[] jar = compileLegacyPlugin();
        var fixture = new TestPackages(Set.of("document.read", "document.edit", "document.events", "commands"));
        // The six-field manifest deliberately omits the newly tracked revision.
        byte[] manifest = """
                {"id":"test.plugin","version":"1.0","apiVersion":1,"publisher":"test",
                 "entryPoint":"compatibility.LegacyPlugin",
                 "permissions":["document.read","document.edit","document.events","commands"]}
                """.getBytes(StandardCharsets.UTF_8);
        byte[] signed = PluginPackager.sign(manifest, jar, fixture.key.getPrivate());
        Path archive = temporary.resolve("legacy.mpx"); Files.write(archive, signed);
        var store = new PluginStore(temporary.resolve("store")); store.install(archive, fixture.policy);
        var state = new AtomicReference<>(new DocumentSnapshot("doc", 7, "Grüße 😀", false));
        var calls = new AtomicInteger();
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                assertEquals("doc", id); calls.incrementAndGet();
                return CompletableFuture.completedFuture(state.get());
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                calls.incrementAndGet(); var old = state.get();
                state.set(new DocumentSnapshot("doc", old.revision() + 1, edit.applyTo(old), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
        };
        var launcher = launcher();
        try (var registry = new PluginRegistry(store, fixture.policy, launcher, event -> { }, Duration.ofSeconds(25))) {
            var handle = registry.start("test.plugin", Set.of("doc"), context, () -> { })
                    .toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(1, handle.manifest().apiVersion());
            assertEquals("append", handle.contributions().commands().getFirst().id());
            assertTrue(handle.contributions().inputRules().isEmpty());
            assertTrue(handle.contributions().settings().fields().isEmpty());
            handle.execute(new PluginCommand("append", "doc")).toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(new DocumentSnapshot("doc", 8, "Grüße 😀 ✓😀", false), state.get());
            assertEquals(2, calls.get());
            handle.closeAsync().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
        // The frozen Plugin interface predates onDocumentEvent. Exercise its current default
        // in a real runner, awaiting the actual framed response rather than a timed sleep.
        try (var reader = Executors.newSingleThreadExecutor();
                var process = launcher.launch(PluginPackages.verify(signed, fixture.policy))) {
            var exchange = reader.submit(() -> {
                JsonFrames.write(process.output(), PluginWire.request(1, "activate", null));
                var activation = JsonFrames.read(process.input()).getAsJsonObject();
                assertEquals(1, activation.get("id").getAsLong()); assertTrue(activation.has("result"));
                JsonFrames.write(process.output(), PluginWire.request(2, "document.event",
                        new DocumentEvent("doc", 8, DocumentEvent.Kind.SAVED, false)));
                var event = JsonFrames.read(process.input()).getAsJsonObject();
                assertEquals(2, event.get("id").getAsLong()); assertTrue(event.get("result").getAsBoolean());
                return null;
            });
            try { exchange.get(30, TimeUnit.SECONDS); }
            finally { exchange.cancel(true); }
        }
    }

    private byte[] compileLegacyPlugin() throws Exception {
        Path baseline = Files.createDirectories(temporary.resolve("baseline"));
        Path source = Files.createDirectories(temporary.resolve("source"));
        Path plugin = Files.createDirectories(temporary.resolve("plugin"));
        List<Path> contracts = new ArrayList<>();
        for (String name : List.of("Plugin", "PluginContext", "PluginManifest", "PluginCommand", "PluginContributions",
                "DocumentSnapshot", "DocumentEdit", "TextEdit")) {
            contracts.add(copySource("baseline/" + name, source.resolve(name + ".java")));
        }
        compile(baseline, baseline, contracts);
        Path entryPoint = copySource("LegacyPlugin", source.resolve("LegacyPlugin.java"));
        compile(plugin, baseline, List.of(entryPoint));
        // Only this class goes into the package. Old SDK stubs must never shadow the real API.
        try (var files = Files.walk(plugin)) {
            assertEquals(List.of("compatibility/LegacyPlugin.class"), files.filter(Files::isRegularFile)
                    .map(p -> plugin.relativize(p).toString()).toList());
        }
        var bytes = new ByteArrayOutputStream();
        try (var output = new JarOutputStream(bytes)) {
            output.putNextEntry(new JarEntry("compatibility/LegacyPlugin.class"));
            Files.copy(plugin.resolve("compatibility/LegacyPlugin.class"), output); output.closeEntry();
        }
        return bytes.toByteArray();
    }

    private Path copySource(String resource, Path destination) throws IOException {
        try (var input = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/compatibility/" + resource + ".java.txt"))) {
            Files.copy(input, destination); return destination;
        }
    }

    private static void compile(Path output, Path classpath, List<Path> sources) {
        var compiler = java.util.Objects.requireNonNull(ToolProvider.getSystemJavaCompiler(), "JDK compiler required");
        var arguments = new ArrayList<>(List.of("--release", "25", "-encoding", "UTF-8", "-proc:none",
                "-implicit:none", "-sourcepath", output.toString(), "-classpath", classpath.toString(), "-d", output.toString()));
        sources.forEach(path -> arguments.add(path.toString()));
        var diagnostics = new ByteArrayOutputStream();
        assertEquals(0, compiler.run(null, diagnostics, diagnostics, arguments.toArray(String[]::new)),
                diagnostics.toString(StandardCharsets.UTF_8));
    }

    private SandboxLauncher launcher() throws Exception {
        if (System.getProperty("os.name").startsWith("Windows")) return SandboxLaunchers.fromInstallation(temporary.resolve("work"));
        List<Path> classes = List.of(location(PluginRunner.class), location(Plugin.class), location(Gson.class));
        String packagedClasspath = System.getProperty("mardexas.test.sandbox.classpath");
        if (packagedClasspath != null) classes = java.util.Arrays.stream(packagedClasspath.split(java.io.File.pathSeparator))
                .map(Path::of).toList();
        return new LinuxSandboxLauncher(Path.of(System.getProperty("mardexas.test.sandbox.javaHome", System.getProperty("java.home"))), classes,
                Path.of(System.getProperty("mardexas.test.sandbox.guard", System.getProperty("mardexas.native.guard"))), temporary.resolve("work"));
    }

    private static Path location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }
}
