/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import de.richmarkdown.ui.EditorWindow;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginRenderingTest {
    @TempDir Path temporary;
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Set<String> GRANTS = Set.of("markdown.render", "preview.render", "print.render",
            "document.read", "document.edit", "document.format", "document.paragraphs");
    private static final Set<String> V2_GRANTS = Set.of("markdown.render.v2", "preview.render.v2",
            "document.read", "document.edit", "document.format", "document.paragraphs");
    private static final String TITLE = "Rendered 😀 <script>literal</script> ![x](file:///private)";
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    private static <T> T await(CompletionStage<T> operation) throws Exception { return operation.toCompletableFuture().get(7, TimeUnit.SECONDS); }

    @Test void explicitV2ProviderPreservesTheOriginalOnDeclineAndAppliesOnlyTheSelectedResult() throws Exception {
        try (var host = new Host(V2_GRANTS)) {
            var original = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            assertThrows(ExecutionException.class, () -> await(host.rendering.renderV2(
                    "example.render", "a-preview", PluginRenderers.Kind.PREVIEW)));
            FxTestUtil.runAndWait(() -> assertThrows(IllegalArgumentException.class, () ->
                    host.rendering.renderV2("missing", "a-preview", PluginRenderers.Kind.PREVIEW)));
            var fallback = await(FxTestUtil.callAndWait(() -> host.rendering.renderV2(
                    "example.render", "decline-preview", PluginRenderers.Kind.PREVIEW)));
            assertEquals("", fallback.pluginId());
            assertSame(original, fallback.document());
            assertFalse(await(FxTestUtil.callAndWait(() -> host.rendering.applyMarkdownV2(
                    "example.render", "decline-markdown"))));
            assertSame(original, FxTestUtil.callAndWait(host.editor::getDocumentSnapshot));
            var selected = await(FxTestUtil.callAndWait(() -> host.rendering.renderV2(
                    "example.render", "b-preview", PluginRenderers.Kind.PREVIEW)));
            assertEquals("b-preview", selected.providerId());
            assertEquals("example.render", selected.pluginId());
            assertEquals(TITLE, selected.document().getText());
            assertSame(original, FxTestUtil.callAndWait(host.editor::getDocumentSnapshot));
            assertTrue(await(FxTestUtil.callAndWait(() -> host.rendering.applyMarkdownV2(
                    "example.render", "a-markdown"))));
            assertEquals(TITLE, FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            assertEquals(List.of("decline-preview", "decline-markdown", "b-preview", "a-markdown"), host.transport.calls);
        }
    }

    @Test void v2ProviderMenusOpenReadOnlyPreviewsAndReportFailedWrites() throws Exception {
        try (var host = new Host(V2_GRANTS)) {
            var errors = new ArrayList<Throwable>();
            var items = FxTestUtil.callAndWait(() -> {
                host.plugins.setErrorHandler(errors::add);
                var menu = (javafx.scene.control.Menu) host.plugins.getMenu().getItems().getFirst();
                return menu.getItems().stream().collect(java.util.stream.Collectors.toMap(
                        javafx.scene.control.MenuItem::getText, item -> item));
            });
            var preview = items.get(de.richmarkdown.i18n.I18n.text("plugins.render.preview") + " — B");
            var markdown = items.get(de.richmarkdown.i18n.I18n.text("plugins.render.markdown") + " — A");
            FxTestUtil.runAndWait(() -> {
                preview.fire();
                assertTrue(preview.isDisable());
            });
            GuiTestSupport.awaitCondition(() -> !preview.isDisable(), "V2 preview opened");
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var dialog = javafx.stage.Window.getWindows().stream()
                        .filter(window -> window instanceof Stage stage && stage.getOwner() == host.window
                                && window.isShowing() && window.getScene().getRoot() instanceof javafx.scene.control.DialogPane)
                        .findFirst().orElseThrow();
                var control = (com.gluonhq.richtextarea.RichTextArea) dialog.getScene().lookup(".rich-text-area");
                assertNotNull(control);
                assertFalse(control.isEditable());
                assertEquals(TITLE, control.getDocument().getText());
                host.editor.getControl().setEditable(false);
                markdown.fire();
            });
            GuiTestSupport.awaitCondition(() -> !markdown.isDisable(), "V2 write rejected");
            FxTestUtil.runAndWait(() -> {
                assertEquals(1, errors.size());
                assertEquals("Hello world", host.editor.getDocumentSnapshot().getText());
                host.plugins.close();
                assertEquals(List.of(host.window), javafx.stage.Window.getWindows());
            });
        }
    }

    @Test void v2ResultForAnEditedDocumentIsDiscarded() throws Exception {
        try (var host = new Host(V2_GRANTS)) {
            host.transport.hold();
            var pending = FxTestUtil.callAndWait(() -> host.rendering.applyMarkdownV2("example.render", "a-markdown"));
            assertTrue(host.transport.entered.await(3, TimeUnit.SECONDS));
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("newer")));
            host.transport.release.countDown();
            assertThrows(ExecutionException.class, () -> await(pending));
            assertEquals("newer", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
    }

    @Test void v2LifecycleDeliversOpenAndChangeBeforeTheTerminalEventOnDisable() throws Exception {
        var grants = new HashSet<>(V2_GRANTS);
        grants.add("document.events.v2");
        try (var host = new Host(grants)) {
            GuiTestSupport.awaitCondition(() -> host.transport.events.contains(DocumentEventV2.Kind.OPENED),
                    "Initial document event");
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("changed")));
            GuiTestSupport.awaitCondition(() -> host.transport.events.contains(DocumentEventV2.Kind.CHANGED),
                    "Document replacement");
            FxTestUtil.runAndWait(() -> host.plugins.disable("example.render"));
            await(host.handle.termination());
            assertEquals(DocumentEventV2.Kind.OPENED, host.transport.events.getFirst());
            assertEquals(DocumentEventV2.Kind.CLOSED, host.transport.events.getLast());
            assertEquals(1, Collections.frequency(host.transport.events, DocumentEventV2.Kind.CLOSED));
        }
    }

    @Test void priorityAndStableTiesProduceSafeImmutableCopiesWithoutChangingSavedState() throws Exception {
        try (var host = new Host()) {
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            boolean modified = FxTestUtil.callAndWait(host.editor::isModified);
            var output = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("example.render", output.pluginId()); assertEquals("a-preview", output.providerId());
            assertEquals(List.of("decline-preview", "a-preview"), host.transport.calls);
            assertEquals(TITLE + "\n\nSecond", output.document().getText());
            for (var decoration : output.document().getDecorations()) {
                assertInstanceOf(TextDecoration.class, decoration.getDecoration());
                assertNull(((TextDecoration) decoration.getDecoration()).getURL());
            }
            FxTestUtil.runAndWait(() -> {
                assertSame(before, host.editor.getDocumentSnapshot()); assertEquals(modified, host.editor.isModified());
                assertTrue(host.editor.getCurrentFile().isEmpty());
            });
            assertTrue(host.transport.sources.stream().allMatch(source -> source.contains("**world**")));
        }
    }

    @Test void markdownReplacesInOneUndoStepAndRequiresAllWritingGrants() throws Exception {
        try (var host = new Host()) {
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            assertTrue(await(FxTestUtil.callAndWait(host.rendering::applyMarkdown)));
            FxTestUtil.runAndWait(() -> {
                assertEquals(TITLE + "\n\nSecond", host.editor.getDocumentSnapshot().getText());
                assertTrue(((RichTextAreaSkin) host.editor.getControl().getSkin()).getViewModel().undoImmediately());
                assertEquals(before.getText(), host.editor.getDocumentSnapshot().getText());
                assertEquals(before.getDecorations(), host.editor.getDocumentSnapshot().getDecorations());
                host.editor.getControl().setEditable(false);
            });
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(host.rendering::applyMarkdown)));
            assertEquals(before.getText(), FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
        try (var host = new Host(Set.of("markdown.render", "document.read", "document.edit"))) {
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(host.rendering::applyMarkdown)));
            assertEquals("Hello world", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
    }

    @Test void interveningEditsAndCancellationNeverCommitLateMarkdown() throws Exception {
        try (var host = new Host()) {
            host.transport.hold();
            var pending = FxTestUtil.callAndWait(host.rendering::applyMarkdown);
            assertTrue(host.transport.entered.await(3, TimeUnit.SECONDS));
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("newer")));
            host.transport.release.countDown();
            assertThrows(ExecutionException.class, () -> await(pending));
            assertEquals("newer", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
        try (var host = new Host()) {
            host.transport.hold();
            var pending = FxTestUtil.callAndWait(host.rendering::applyMarkdown).toCompletableFuture();
            assertTrue(host.transport.entered.await(3, TimeUnit.SECONDS));
            assertTrue(pending.cancel(false)); host.transport.release.countDown();
            await(host.handle.termination());
            assertEquals("Hello world", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
    }

    @Test void replacementCannotDeleteAtomicObjectsWithoutTheirGrantAndMetadataIsBounded() throws Exception {
        try (var host = new Host()) {
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("\ufeff@Name\ufeff")));
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(host.rendering::applyMarkdown)));
            assertSame(before, FxTestUtil.callAndWait(host.editor::getDocumentSnapshot));
        }
        try (var host = new Host()) {
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("text", List.of(
                    new com.gluonhq.richtextarea.model.DecorationModel(0, 4,
                            TextDecoration.builder().presets().url("x".repeat(300_000)).build(),
                            com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build())), 0)));
            var fallback = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("", fallback.pluginId()); assertTrue(host.transport.calls.isEmpty());
        }
        try (var host = new Host()) {
            String source = "p".repeat(24_000);
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document(source)));
            var output = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("example.render", output.pluginId());
            assertTrue(host.transport.sources.stream().allMatch(source::equals));
            host.transport.calls.clear();
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("p".repeat(PluginRenderers.MAX_BYTES + 1))));
            var fallback = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("", fallback.pluginId()); assertTrue(host.transport.calls.isEmpty());
        }
    }

    @Test void fallbackEmptyOutputAndConsentHaveDistinctMeanings() throws Exception {
        try (var host = new Host()) {
            host.transport.declineAll = true;
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            var fallback = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("", fallback.pluginId()); assertSame(before, fallback.document());
            host.transport.declineAll = false; host.transport.empty = true;
            var empty = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PREVIEW)));
            assertEquals("example.render", empty.pluginId()); assertEquals("", empty.document().getText());
        }
        try (var host = new Host(Set.of("document.read"))) {
            var fallback = await(FxTestUtil.callAndWait(() -> host.rendering.render(PluginRenderers.Kind.PRINT)));
            assertEquals("", fallback.pluginId()); assertTrue(host.transport.calls.isEmpty());
        }
    }

    @Test void renderingMenusTrackBusyStateAndSurfaceReadOnlyFailure() throws Exception {
        try (var host = new Host()) {
            var errors = new ArrayList<Throwable>();
            var items = FxTestUtil.callAndWait(() -> {
                host.plugins.setErrorHandler(errors::add);
                var menu = (javafx.scene.control.Menu) host.plugins.getMenu().getItems().getFirst();
                return menu.getItems().stream().collect(java.util.stream.Collectors.toMap(
                        javafx.scene.control.MenuItem::getText, item -> item));
            });
            var preview = items.get(de.richmarkdown.i18n.I18n.text("plugins.render.preview"));
            var markdown = items.get(de.richmarkdown.i18n.I18n.text("plugins.render.markdown"));
            FxTestUtil.runAndWait(() -> {
                preview.fire();
                assertTrue(preview.isDisable());
            });
            GuiTestSupport.awaitCondition(() -> !preview.isDisable(), "Preview opened");
            FxTestUtil.runAndWait(() -> {
                var dialog = javafx.stage.Window.getWindows().stream().filter(w -> w != host.window)
                        .findFirst().orElseThrow();
                assertFalse(((com.gluonhq.richtextarea.RichTextArea) dialog.getScene()
                        .lookup(".rich-text-area")).isEditable());
                markdown.fire();
                assertTrue(markdown.isDisable());
            });
            GuiTestSupport.awaitCondition(() -> !markdown.isDisable(), "Markdown applied");
            FxTestUtil.runAndWait(() -> {
                assertTrue(errors.isEmpty());
                assertEquals(TITLE + "\n\nSecond", host.editor.getDocumentSnapshot().getText());
                assertEquals(List.of(host.window), javafx.stage.Window.getWindows());
                host.editor.getControl().setEditable(false);
                markdown.fire();
            });
            GuiTestSupport.awaitCondition(() -> !markdown.isDisable(), "Read-only document rejected");
            FxTestUtil.runAndWait(() -> {
                assertEquals(1, errors.size());
                assertEquals(TITLE + "\n\nSecond", host.editor.getDocumentSnapshot().getText());
            });
        }
    }

    @Test void previewsAreReadOnlyAndInvalidatedByDocumentChangesAndClose() throws Exception {
        try (var host = new Host()) {
            await(FxTestUtil.callAndWait(host.rendering::showPreview));
            GuiTestSupport.pulses();
            var preview = FxTestUtil.callAndWait(() -> {
                var dialog = javafx.stage.Window.getWindows().stream().filter(w -> w.isShowing() && w != host.window).findFirst().orElseThrow();
                var control = (com.gluonhq.richtextarea.RichTextArea) dialog.getScene().lookup(".rich-text-area");
                assertNotNull(control); assertFalse(control.isEditable());
                host.editor.replaceDocument(new Document("changed"));
                return Map.entry(dialog, control);
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                assertFalse(preview.getKey().isShowing());
                assertNull(preview.getValue().getSkin());
            });
            await(FxTestUtil.callAndWait(host.rendering::showPreview));
            FxTestUtil.runAndWait(() -> {
                host.plugins.close();
                assertEquals(1, javafx.stage.Window.getWindows().stream().filter(javafx.stage.Window::isShowing).count());
                assertThrows(IllegalStateException.class, () -> host.rendering.render(PluginRenderers.Kind.PREVIEW));
            });
        }
    }

    @Test void closingRegistrationDisposesFallbackPreviewWithoutProviders() throws Exception {
        try (var host = new Host()) {
            var fallback = FxTestUtil.callAndWait(() -> {
                host.plugins.disable("example.render");
                return host.plugins.rendering();
            });
            await(FxTestUtil.callAndWait(fallback::showPreview));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var preview = javafx.stage.Window.getWindows().stream()
                        .filter(window -> window instanceof Stage stage && stage.getOwner() == host.window
                                && stage.isShowing() && stage.getScene().getRoot() instanceof javafx.scene.control.DialogPane)
                        .findFirst().orElseThrow();
                var control = (com.gluonhq.richtextarea.RichTextArea) preview.getScene().lookup(".rich-text-area");
                assertNotNull(control);
                host.plugins.close();
                assertFalse(preview.isShowing());
                assertNull(control.getSkin());
                assertTrue(host.window.isShowing());
            });
        }
    }

    @Test void printUsesTheHostDialogPathWithoutReplacingTheDocument() throws Exception {
        try (var host = new Host()) {
            var original = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            await(FxTestUtil.callAndWait(host.rendering::print));
            assertTrue(host.window.noPrinter.await(3, TimeUnit.SECONDS));
            FxTestUtil.runAndWait(() -> {
                assertSame(original, host.editor.getDocumentSnapshot());
                assertEquals(TITLE + "\n\nSecond", host.window.copy.getText());
            });
        }
    }

    private static final class TestWindow extends EditorWindow {
        final CountDownLatch noPrinter = new CountDownLatch(1);
        Document copy;
        @Override public void printSnapshot(Document document) { copy = document; super.printSnapshot(document); }
        @Override protected List<javafx.print.Printer> listPrinters() { return List.of(); }
        @Override protected void showNoPrinterMessage() { noPrinter.countDown(); }
    }
    private final class Host implements AutoCloseable {
        private final MarkdownEditor editor;
        private final Stage stage;
        private final TestWindow window;
        private final Transport transport;
        private final PluginRegistry registry;
        private final EditorPlugins plugins;
        private final PluginRegistry.Handle handle;
        private final EditorPluginRendering rendering;
        Host() throws Exception { this(GRANTS); }
        Host(Set<String> consent) throws Exception {
            boolean v2 = consent.contains("markdown.render.v2");
            var grants = v2 ? consent : GRANTS;
            var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var policy = new PluginPolicy(Map.of("publisher", key.getPublic()), Set.of("example.render"), Set.of(), grants);
            var manifest = new PluginManifest("example.render", "1", v2 ? 2 : 1, "publisher", PluginPerformanceFixture.class.getName(), grants);
            byte[] jar;
            try (var bytes = new ByteArrayOutputStream(); var output = new java.util.jar.JarOutputStream(bytes)) {
                String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
                output.putNextEntry(new java.util.jar.JarEntry(name));
                try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) { Objects.requireNonNull(input).transferTo(output); }
                output.closeEntry(); output.finish(); jar = bytes.toByteArray();
            }
            Path archive = temporary.resolve("files.mpx");
            var metadata = JSON.toJsonTree(manifest).getAsJsonObject(); metadata.addProperty("minimumApiRevision", 3);
            Files.write(archive, PluginPackager.sign(JSON.toJson(metadata).getBytes(StandardCharsets.UTF_8), jar, key.getPrivate()));
            var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
            transport = new Transport(v2);
            registry = new PluginRegistry(store, policy, verified -> transport, event -> { }, Duration.ofSeconds(4));
            window = FxTestUtil.callAndWait(TestWindow::new);
            editor = FxTestUtil.callAndWait(window::getEditor);
            stage = window;
            FxTestUtil.runAndWait(window::show);
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> editor.setMarkdown("Hello **world**"));
            plugins = FxTestUtil.callAndWait(() -> EditorPlugins.forWindow(window, registry, consent));
            handle = await(FxTestUtil.callAndWait(() -> plugins.enable("example.render")));
            rendering = FxTestUtil.callAndWait(plugins::rendering);
        }
        @Override public void close() {
            transport.release.countDown();
            FxTestUtil.runAndWait(() -> { plugins.close(); window.disposeFeatures(); stage.hide(); FxTestUtil.hideAllWindows(); });
            registry.close();
        }
    }

    private static JsonObject response(long id, Object value) {
        var object = new JsonObject(); object.addProperty("id", id); object.add("result", JSON.toJsonTree(value)); return object;
    }
    private static final class Transport implements SandboxProcess {
        private final PipedInputStream hostInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream hostOutput = new PipedOutputStream();
        private final PipedInputStream runnerInput = new PipedInputStream(2 * JsonFrames.MAX_BYTES);
        private final PipedOutputStream runnerOutput = new PipedOutputStream();
        private final List<String> calls = new CopyOnWriteArrayList<>();
        private final List<String> sources = new CopyOnWriteArrayList<>();
        private final List<DocumentEventV2.Kind> events = new CopyOnWriteArrayList<>();
        private volatile boolean declineAll;
        private volatile boolean empty;
        private volatile CountDownLatch entered = new CountDownLatch(0);
        private volatile CountDownLatch release = new CountDownLatch(0);
        private final Thread runner;
        void hold() { entered = new CountDownLatch(1); release = new CountDownLatch(1); }
        Transport(boolean v2) throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject(); long id = request.get("id").getAsLong();
                        Object result = switch (request.get("method").getAsString()) {
                            case "activate" -> new PluginContributions(List.of());
                            case "renderers" -> new PluginRenderers.Catalog(Arrays.stream(PluginRenderers.Kind.values())
                                    .filter(kind -> !v2 || kind != PluginRenderers.Kind.PRINT).flatMap(kind -> {
                                String suffix = kind.name().toLowerCase(Locale.ROOT);
                                return java.util.stream.Stream.of(
                                        new PluginRenderers.Provider("decline-" + suffix, "Decline", kind, 100),
                                        new PluginRenderers.Provider("b-" + suffix, "B", kind, 0),
                                        new PluginRenderers.Provider("a-" + suffix, "A", kind, 0));
                            }).toList());
                            case "document.event.v2" -> {
                                events.add(JSON.fromJson(request.get("argument"), DocumentEventV2.class).kind());
                                yield true;
                            }
                            case "render.v2" -> {
                                var argument = JSON.fromJson(request.get("argument"), PluginRenderersV2.Request.class);
                                calls.add(argument.providerId());
                                sources.add(argument.source());
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                if (argument.providerId().startsWith("decline-")) yield new PluginRenderersV2.Result(false, List.of());
                                var run = new PluginRenderersV2.Run(TITLE, true, false, false, false, false, "");
                                var block = new PluginRenderersV2.Block(PluginRenderersV2.Kind.PARAGRAPH,
                                        0, 1, false, "", "", List.of(run), List.of());
                                yield new PluginRenderersV2.Result(true, List.of(block));
                            }
                            case "render" -> {
                                var argument = request.getAsJsonObject("argument");
                                String provider = argument.get("providerId").getAsString(); calls.add(provider);
                                sources.add(argument.get("source").getAsString());
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                boolean handled = !declineAll && !provider.startsWith("decline-");
                                yield new PluginRenderers.Result(handled, !handled || empty ? List.of() : List.of(
                                        new PluginRenderers.Block(1, List.of(new PluginRenderers.Run(TITLE, true, true, false, false))),
                                        new PluginRenderers.Block(0, List.of()),
                                        new PluginRenderers.Block(0, List.of(new PluginRenderers.Run("Second", false, false, true, true)))));
                            }
                            default -> throw new IOException("Unexpected callback");
                        };
                        JsonFrames.write(runnerOutput, response(id, result));
                    }
                } catch (Exception ignored) { /* Observable host assertions detect transport failure. */ }
            }, "editor-render-transport"); runner.setDaemon(true); runner.start();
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
