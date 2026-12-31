/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.Gson;
import de.richmarkdown.plugins.*;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@org.junit.jupiter.api.condition.EnabledOnOs(org.junit.jupiter.api.condition.OS.LINUX)
@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class LinuxSandboxTest {
    @TempDir Path temporary;

    @Test void installationProbeExercisesCurrentRichBinaryAndStoredModelContracts() throws Exception {
        PluginInstallationProbe.main(new String[]{temporary.resolve("installation-probe").toString()});
    }

    private LinuxSandboxLauncher launcher() throws Exception {
        return launcher(Path.of(System.getProperty("mardexas.test.sandbox.javaHome", System.getProperty("java.home"))));
    }

    private LinuxSandboxLauncher launcher(Path javaHome) throws Exception {
        List<Path> classes = List.of(location(PluginRunner.class), location(Plugin.class), location(Gson.class));
        String packagedClasspath = System.getProperty("mardexas.test.sandbox.classpath");
        if (packagedClasspath != null) classes = java.util.Arrays.stream(packagedClasspath.split(java.io.File.pathSeparator))
                .map(Path::of).toList();
        return new LinuxSandboxLauncher(javaHome, classes,
                Path.of(System.getProperty("mardexas.test.sandbox.guard", System.getProperty("mardexas.native.guard"))), temporary.resolve("work"));
    }

    private static Path location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
    }

    @Test void incompleteSecurityConfigurationRemovesStagingFilesBeforeProcessStartup() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(FlatpakSandboxHost.current() == null);
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        var plugin = store.load("test.plugin", fixture.policy);

        Path javaHome = temporary.resolve("incomplete-jre");
        Path bin = Files.createDirectories(javaHome.resolve("bin"));
        Files.createSymbolicLink(bin.resolve("java"), Path.of(System.getProperty("java.home"), "bin/java"));
        Path security = Files.createDirectories(javaHome.resolve("conf/security"));
        Files.writeString(security.resolve("partial"), "incomplete");

        var sandbox = launcher(javaHome);
        var failure = assertThrows(IOException.class, () -> sandbox.launch(plugin));
        assertEquals("JDK java.security missing", failure.getMessage());
        try (var files = Files.list(temporary.resolve("work"))) {
            assertEquals(0, files.count());
        }
        assertEquals(plugin.manifest(), store.load("test.plugin", fixture.policy).manifest());
    }

    @Test void closeRemovesStagedPluginAndSecurityFilesEvenWhenTheDirectoryCannotBeRemoved() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(FlatpakSandboxHost.current() == null);
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        var plugin = store.load("test.plugin", fixture.policy);
        Path stage;
        try (var process = launcher().launch(plugin)) {
            try (var directories = Files.list(temporary.resolve("work"))) {
                stage = directories.findFirst().orElseThrow();
            }
            assertTrue(Files.isRegularFile(stage.resolve("plugin.jar")));
            assertTrue(Files.isRegularFile(stage.resolve("security/java.security")));
            Files.writeString(stage.resolve("keep"), "unrelated");
            process.close();
            assertThrows(IOException.class, () -> {
                process.output().write(0);
                process.output().flush();
            });
        }
        assertTrue(Files.notExists(stage.resolve("plugin.jar")));
        assertTrue(Files.notExists(stage.resolve("security")));
        assertEquals("unrelated", Files.readString(stage.resolve("keep")));
    }

    @Test void dataOnlyRenderersRunInTheIsolatedJavaProcess() throws Exception {
        var grants = Set.of("markdown.render", "preview.render", "print.render", "document.read", "commands", "settings");
        var fixture = new TestPackages(grants);
        var store = new PluginStore(temporary.resolve("store")); store.install(fixture.write(temporary), fixture.policy);
        try (var registry = new PluginRegistry(store, fixture.policy, launcher(), event -> { }, Duration.ofSeconds(25))) {
            var registration = registry.registerDocument("test.plugin", "document", sharedContext(
                    new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("document", 0, "host", false)),
                    new AtomicBoolean()), () -> { }, grants).toCompletableFuture().get(30, TimeUnit.SECONDS);
            var handle = registration.handle();
            assertEquals(3, handle.renderers().providers().size());
            for (var kind : PluginRenderers.Kind.values()) {
                String text = "Grüße 😀 日本語 ![literal](file:///private)";
                var result = handle.render(new PluginRenderers.Request("document", 0, kind.name().toLowerCase(java.util.Locale.ROOT), kind, text))
                        .toCompletableFuture().get(25, TimeUnit.SECONDS);
                assertTrue(result.handled()); assertEquals(text, result.blocks().getFirst().runs().getFirst().text());
            }
            registration.close(); handle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test void dataOnlyFileConversionsRunInTheIsolatedJavaProcess() throws Exception {
        var grants = Set.of("file.import", "file.export", "document.read", "document.edit", "commands", "settings");
        var fixture = new TestPackages(grants);
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        try (var registry = new PluginRegistry(store, fixture.policy, launcher(), event -> { }, Duration.ofSeconds(25))) {
            var registration = registry.registerDocument("test.plugin", "document", sharedContext(
                    new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("document", 0, "host", false)),
                    new AtomicBoolean()), () -> { }, grants).toCompletableFuture().get(30, TimeUnit.SECONDS);
            var handle = registration.handle();
            assertEquals("literal", handle.fileFormats().formats().getFirst().id());
            for (var direction : PluginFileFormats.Direction.values()) {
                String text = "Grüße 😀 日本語 <script>literal</script>";
                var result = handle.convertFile(new PluginFileFormats.Request("document", "literal", direction, text))
                        .toCompletableFuture().get(25, TimeUnit.SECONDS);
                assertEquals((direction == PluginFileFormats.Direction.IMPORT ? "I:" : "E:") + text, result.text());
            }
            assertThrows(java.util.concurrent.ExecutionException.class, () -> handle.convertFile(new PluginFileFormats.Request(
                    "other", "literal", PluginFileFormats.Direction.EXPORT, "private")).toCompletableFuture().get(3, TimeUnit.SECONDS));
            assertFalse(handle.isStopped());
            registration.close(); handle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
        }
    }

    @Test void oneIsolatedRunnerServesIndependentRevocableDocuments() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        var first = new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("first", 1, "First", false));
        var second = new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("second", 1, "Second", false));
        var revokedFirst = new AtomicBoolean();
        var revokedSecond = new AtomicBoolean();
        var launches = new java.util.concurrent.atomic.AtomicInteger();
        var isolated = launcher();
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            launches.incrementAndGet(); return isolated.launch(verified);
        }, event -> { }, Duration.ofSeconds(25))) {
            var a = registry.registerDocument("test.plugin", "first", sharedContext(first, revokedFirst),
                    () -> revokedFirst.set(true), Set.of()).toCompletableFuture().get(30, TimeUnit.SECONDS);
            var b = registry.registerDocument("test.plugin", "second", sharedContext(second, revokedSecond),
                    () -> revokedSecond.set(true), Set.of()).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertSame(a.handle(), b.handle()); assertEquals(1, launches.get());
            a.handle().execute(new PluginCommand("builtin", "first")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            a.handle().execute(new PluginCommand("append", "first")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals("First!", first.get().text()); assertEquals("Second", second.get().text());
            a.close();
            assertTrue(revokedFirst.get()); assertFalse(revokedSecond.get());
            b.handle().execute(new PluginCommand("builtin", "second")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            b.handle().execute(new PluginCommand("append", "second")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals("Second!", second.get().text()); assertEquals("First!", first.get().text());
            assertFalse(b.handle().isStopped());
            b.close(); b.handle().termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(revokedSecond.get());
        }
    }

    private static PluginContext sharedContext(java.util.concurrent.atomic.AtomicReference<DocumentSnapshot> state, AtomicBoolean revoked) {
        return new PluginContext() {
            @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
                if (revoked.get()) return CompletableFuture.failedFuture(new SecurityException());
                command.validateAgainst(state.get());
                assertEquals(DocumentCommand.Kind.SELECT_ALL, command.kind());
                return CompletableFuture.completedFuture(new DocumentCommand.Result(state.get().documentId(), state.get().revision(), true));
            }
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                if (revoked.get() || !state.get().documentId().equals(id)) return CompletableFuture.failedFuture(new SecurityException());
                return CompletableFuture.completedFuture(state.get());
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                if (revoked.get()) return CompletableFuture.failedFuture(new SecurityException());
                var current = state.get(); edit.validateAgainst(current);
                var change = edit.changes().getFirst();
                var text = current.text().substring(0, change.start()) + change.text() + current.text().substring(change.end());
                state.set(new DocumentSnapshot(current.documentId(), current.revision() + 1, text, false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
        };
    }

    @Test void isolatesFilesystemNetworkAndProcessesAndBrokersAuthorizedEdits() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        var revoked = new AtomicBoolean();
        var state = new java.util.concurrent.atomic.AtomicReference<>(new DocumentSnapshot("doc", 1, "Hello", false));
        var views = new java.util.concurrent.atomic.AtomicInteger();
        var contentCalls = new java.util.concurrent.atomic.AtomicInteger();
        PluginContext context = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.completedFuture(state.get()); }
            private CompletionStage<Long> contentChanged() {
                contentCalls.incrementAndGet();
                var current = state.get(); state.set(new DocumentSnapshot("doc", current.revision() + 1, current.text(), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
            @Override public CompletionStage<Long> applyLinks(DocumentLinks links) {
                links.validateAgainst(state.get()); assertEquals("https://example.org", links.spans().getFirst().target());
                return contentChanged();
            }
            @Override public CompletionStage<Long> applyBlockEdit(DocumentBlockEdit edit) {
                edit.validateAgainst(state.get()); assertEquals("@Name", edit.content());
                return contentChanged();
            }
            @Override public CompletionStage<Long> applyImageEdit(DocumentImageEdit edit) {
                edit.validateAgainst(state.get()); assertEquals(new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), edit.image());
                return contentChanged();
            }
            @Override public CompletionStage<Void> publishView(PluginView view) {
                view.validateAgainst(state.get()); views.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            }
            @Override public CompletionStage<Long> applyFormatting(DocumentFormatting formatting) {
                var current = state.get(); formatting.validateAgainst(current);
                assertEquals(new DocumentFormatting.Style("Noto Sans", 20.0, null, "#123456", null, "java"),
                        formatting.spans().getFirst().style());
                state.set(new DocumentSnapshot("doc", current.revision() + 1, current.text(), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
            @Override public CompletionStage<Long> applyParagraphFormatting(DocumentParagraphFormatting formatting) {
                var current = state.get(); formatting.validateAgainst(current);
                assertEquals(2, formatting.spans().getFirst().style().headingLevel());
                assertEquals(DocumentParagraphFormatting.Alignment.CENTER, formatting.spans().getFirst().style().alignment());
                state.set(new DocumentSnapshot("doc", current.revision() + 1, current.text(), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
            @Override public CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query query) {
                var current = state.get(); query.validateAgainst(current);
                return CompletableFuture.completedFuture(new DocumentStructure("doc", current.revision(), current.text().length(), 0,
                        current.text().length(), false, false, List.of(new DocumentStructure.Paragraph(0, current.text().length(), 2,
                                DocumentParagraphFormatting.Alignment.CENTER, DocumentParagraphFormatting.ListStyle.NONE, 0, 1, true, false, 0, 0))));
            }
            @Override public CompletionStage<DocumentTable.Snapshot> readTable(DocumentPosition query) {
                query.validateAgainst(state.get());
                return CompletableFuture.completedFuture(new DocumentTable.Snapshot("doc", state.get().revision(), query.position(), query.position(), query.position(), null, false));
            }
            @Override public CompletionStage<DocumentObjects> readObjects(DocumentObjects.Query query) {
                query.validateAgainst(state.get());
                return CompletableFuture.completedFuture(new DocumentObjects("doc", state.get().revision(), state.get().text().length(),
                        query.start(), state.get().text().length(), false, false, List.of()));
            }
            @Override public CompletionStage<DocumentTable.Snapshot> readRichTable(DocumentPosition query) { return readTable(query); }
            @Override public CompletionStage<Long> applyTableEdit(DocumentTableEdit edit) {
                var current = state.get(); edit.validateAgainst(current);
                assertEquals(DocumentTableEdit.Operation.INSERT, edit.operation());
                assertEquals("literal😀", edit.table().rows().getFirst().getFirst().text());
                var cell = edit.table().rows().getFirst().getFirst();
                assertEquals(DocumentTable.Alignment.CENTER, cell.alignment());
                assertEquals(true, cell.formatting().getFirst().bold());
                assertEquals("https://example.org", cell.links().getFirst().target());
                state.set(new DocumentSnapshot("doc", current.revision() + 1, current.text(), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
                var current = state.get();
                state.set(new DocumentSnapshot("doc", current.revision() + 1, edit.applyTo(current), false));
                return CompletableFuture.completedFuture(state.get().revision());
            }
        };
        try (var registry = new PluginRegistry(store, fixture.policy, launcher(), event -> { }, Duration.ofSeconds(20))) {
            var handle = registry.start("test.plugin", Set.of("doc"), context, () -> revoked.set(true), Set.of("settings"))
                    .toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("append", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals("Hello!", state.get().text());
            handle.execute(new PluginCommand("settings", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            var settings = handle.readSettings().toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(1, settings.revision()); assertEquals("3", settings.values().get("count"));
            assertEquals(2, handle.writeSettings(new PluginSettings.Update(1, Map.of("count", "4")))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS).revision());
            handle.execute(new PluginCommand("settings", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(3, handle.readSettings().toCompletableFuture().get(5, TimeUnit.SECONDS).revision());
            handle.execute(new PluginCommand("format", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(3, state.get().revision());
            handle.execute(new PluginCommand("paragraphs", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(4, state.get().revision());
            handle.execute(new PluginCommand("structure", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("tables", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(5, state.get().revision());
            handle.execute(new PluginCommand("content", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(3, contentCalls.get()); assertEquals(8, state.get().revision());
            handle.execute(new PluginCommand("view", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(1, views.get());
            handle.offerDocumentEvent(new DocumentEvent("doc", state.get().revision(), DocumentEvent.Kind.SAVED, false));
            org.junit.jupiter.api.Assertions.assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                while (views.get() != 2 || handle.isBusy()) Thread.sleep(5);
            });
            String large = "x".repeat(1024 * 1024);
            state.set(new DocumentSnapshot("doc", state.get().revision() + 1, large, false));
            handle.execute(new PluginCommand("append", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertEquals(large + "!", state.get().text());
            assertThrows(Exception.class, () -> handle.execute(new PluginCommand("append", "foreign")).toCompletableFuture().join());
            registry.updatePolicy(new PluginPolicy(Map.of(), Set.of(), Set.of("test.plugin"), Set.of()));
            assertTrue(revoked.get());
            assertTrue(handle.isStopped());
            assertThrows(Exception.class, () -> handle.execute(new PluginCommand("append", "doc")).toCompletableFuture().join());
        }
    }

    @Test void containsMemoryThreadAndTemporaryStorageExhaustionAndReusesOnlyTerminatedSlots() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store")); store.install(fixture.write(temporary), fixture.policy);
        PluginContext denied = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
        try (var registry = new PluginRegistry(store, fixture.policy, launcher(), event -> { }, Duration.ofSeconds(20))) {
            var handle = registry.start("test.plugin", Set.of("doc"), denied, () -> { }).toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("temporary", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("threads", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
            assertThrows(Exception.class, () -> handle.execute(new PluginCommand("memory", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS));
            handle.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
            var replacement = registry.start("test.plugin", Set.of("doc"), denied, () -> { }).toCompletableFuture().get(25, TimeUnit.SECONDS);
            replacement.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(25, TimeUnit.SECONDS);
        }
    }

    @Test void killsHungAndCrashedPluginsAndRejectsOverlap() throws Exception {
        var fixture = new TestPackages();
        var store = new PluginStore(temporary.resolve("store"));
        store.install(fixture.write(temporary), fixture.policy);
        PluginContext denied = new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
        var events = new java.util.concurrent.CopyOnWriteArrayList<PluginAudit.Event>();
        try (var registry = new PluginRegistry(store, fixture.policy, launcher(), events::add, Duration.ofSeconds(15))) {
            var handle = registry.start("test.plugin", Set.of("doc"), denied, () -> { }).toCompletableFuture().get(20, TimeUnit.SECONDS);
            var loop = handle.execute(new PluginCommand("loop", "doc"));
            assertThrows(Exception.class, () -> handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().join());
            assertThrows(Exception.class, () -> loop.toCompletableFuture().get(20, TimeUnit.SECONDS));
            assertTrue(handle.isStopped());
            assertTrue(events.stream().anyMatch(event -> event.kind() == PluginAudit.Kind.TIMED_OUT));
            handle.termination().toCompletableFuture().get(5, TimeUnit.SECONDS);
            var second = registry.start("test.plugin", Set.of("doc"), denied, () -> { }).toCompletableFuture().get(20, TimeUnit.SECONDS);
            assertThrows(Exception.class, () -> second.execute(new PluginCommand("crash", "doc")).toCompletableFuture().get(20, TimeUnit.SECONDS));
            assertTrue(second.isStopped());
        }
    }
}
