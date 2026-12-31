/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import de.richmarkdown.plugins.runtime.*;
import javafx.scene.Scene;
import javafx.scene.control.Menu;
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
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginFilesTest {
    @TempDir Path temporary;
    private static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private static final Set<String> GRANTS = Set.of("file.import", "file.export", "document.read", "document.edit");
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void resourceSessionReadsOnlyWhileTheMatchingExportIsActive() throws Exception {
        var grants = Set.of("file.export","document.read","content.model","content.fields","content.resources");
        var editor = FxTestUtil.callAndWait(MarkdownEditor::new);
        var session = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, grants));
        var stage = FxTestUtil.callAndWait(() -> {
            var window = new Stage(); window.setScene(new Scene(editor.getControl(), 800, 500)); window.show(); return window;
        });
        try {
            GuiTestSupport.pulses();
            // JavaFX may still be reading the image when JUnit removes the temporary directory.
            String reference = EditorPluginFilesTest.class.getResource("/pic.png").toExternalForm();
            FxTestUtil.runAndWait(() -> {
                editor.replaceDocument(PluginResourceBundlesTest.document(reference));
                session.setExportAssets(PluginResourceBundles.copyAssets(Map.of(reference,PluginResourceBundlesTest.image(20))));
            });
            var capture = FxTestUtil.callAndWait(() -> session.captureResourceExport("literal"));
            var bundle = await(session.prepareResourceExport(capture, () -> false));
            var read = new PluginResources.Read(session.documentId(),capture.source().source().revision(),bundle.request().exportId(),"r0",0,20);
            assertThrows(ExecutionException.class, () -> await(session.readExportResource(read)));
            session.beginResourceExport(bundle); assertEquals(20,await(session.readExportResource(read)).totalLength());
            assertThrows(IllegalStateException.class, () -> session.beginResourceExport(bundle));
            session.endResourceExport(bundle); assertThrows(ExecutionException.class, () -> await(session.readExportResource(read)));
            session.beginResourceExport(bundle);
            FxTestUtil.runAndWait(() -> session.setExportAssets(Map.of()));
            assertThrows(ExecutionException.class, () -> await(session.readExportResource(read)));
            assertThrows(SecurityException.class, () -> session.beginResourceExport(bundle));
            assertThrows(ExecutionException.class, () -> await(session.prepareResourceExport(capture, () -> false)));
            // Reinstalling the same map also invalidates a prepared export, including inline-only exports.
            var emptyCapture = FxTestUtil.callAndWait(() -> {
                editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("literal"));
                return session.captureResourceExport("literal");
            });
            var emptyBundle = await(session.prepareResourceExport(emptyCapture, () -> false));
            FxTestUtil.runAndWait(() -> session.setExportAssets(Map.of()));
            assertThrows(SecurityException.class, () -> session.beginResourceExport(emptyBundle));
            var freshCapture = FxTestUtil.callAndWait(() -> session.captureResourceExport("literal"));
            var freshBundle = await(session.prepareResourceExport(freshCapture, () -> false));
            session.beginResourceExport(freshBundle); session.revoke();
            assertThrows(ExecutionException.class, () -> await(session.readExportResource(read)));
            assertThrows(IllegalStateException.class, () -> session.beginResourceExport(freshBundle));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    }

    @Test void fileMenusDispatchTheChosenFormatAndRecoverFromCancellationAndFailure() throws Exception {
        var source = temporary.resolve("source.txt");
        var target = temporary.resolve("target.txt");
        Files.writeString(source, "Grüße 😀");
        var choices = new ArrayList<Boolean>();
        var errors = new ArrayList<Throwable>();
        try (var host = new Host(false, false, (chooser, owner, importing) -> {
            assertNotNull(owner);
            assertEquals(List.of("*.txt"), chooser.getExtensionFilters().getFirst().getExtensions());
            choices.add(importing);
            if (choices.size() == 1) return null;
            if (choices.size() == 2) throw new IllegalStateException("chooser");
            return (importing ? source : target).toFile();
        })) {
            var items = FxTestUtil.callAndWait(() -> {
                host.plugins.setErrorHandler(errors::add);
                var menu = (Menu) host.plugins.getMenu().getItems().getFirst();
                return menu.getItems().stream().map(group -> ((Menu) group).getItems().getFirst()).toList();
            });
            var input = items.getFirst();
            var output = items.getLast();
            FxTestUtil.runAndWait(() -> {
                input.fire();
                assertFalse(input.isDisable());
                assertTrue(errors.isEmpty());
                output.fire();
                assertFalse(output.isDisable());
                assertEquals("chooser", errors.getFirst().getMessage());
                assertEquals(0, host.transport.conversions.get());
                input.fire();
                assertTrue(input.isDisable());
            });
            GuiTestSupport.awaitCondition(() -> !input.isDisable(), "Import finished");
            FxTestUtil.runAndWait(() -> {
                assertEquals("Hello world[Grüße 😀]", host.editor.getDocumentSnapshot().getText());
                output.fire();
                assertTrue(output.isDisable());
            });
            GuiTestSupport.awaitCondition(() -> !output.isDisable(), "Export finished");
            assertEquals("[Hello world[Grüße 😀]]", Files.readString(target));
            Files.write(source, new byte[]{(byte) 0xc3, 0x28});
            FxTestUtil.runAndWait(input::fire);
            GuiTestSupport.awaitCondition(() -> !input.isDisable(), "Invalid UTF-8 rejected");
            FxTestUtil.runAndWait(() -> {
                assertEquals(2, errors.size());
                assertEquals(List.of(true, false, true, false, true), choices);
                assertEquals("Hello world[Grüße 😀]", host.editor.getDocumentSnapshot().getText());
            });
        }
    }

    @Test void importsLiteralTextWithOneUndoAndExportsWithoutMutatingTheEditor() throws Exception {
        try (var host = new Host()) {
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            boolean modified = FxTestUtil.callAndWait(host.editor::isModified);
            assertEquals("[Hello world]", await(FxTestUtil.callAndWait(() -> host.files.exportText("literal"))));
            FxTestUtil.runAndWait(() -> {
                assertSame(before, host.editor.getDocumentSnapshot()); assertEquals(modified, host.editor.isModified());
                var menu = (Menu) host.plugins.getMenu().getItems().getFirst();
                assertEquals(2, menu.getItems().size());
                for (var item : menu.getItems()) assertEquals(1, ((Menu) item).getItems().size());
            });
            String imported = "\nGrüße 😀 <script>literal</script> ![image](file:///private)";
            await(FxTestUtil.callAndWait(() -> host.files.importText("literal", imported)));
            FxTestUtil.runAndWait(() -> {
                assertEquals("Hello world[" + imported + "]", host.editor.getDocumentSnapshot().getText());
                assertTrue(host.editor.getCurrentFile().isEmpty());
                assertTrue(((RichTextAreaSkin) host.editor.getControl().getSkin()).getViewModel().undoImmediately());
                assertEquals(before.getText(), host.editor.getDocumentSnapshot().getText());
                assertEquals(before.getDecorations(), host.editor.getDocumentSnapshot().getDecorations());
            });
        }
    }

    @Test void hostFileIoEnforcesUtf8LimitsAndProtectsTheAssociatedFileAndAliases() throws Exception {
        try (var host = new Host()) {
            Path source = temporary.resolve("source.txt"); Files.writeString(source, "日本語 😀\r\n", StandardCharsets.UTF_8);
            await(FxTestUtil.callAndWait(() -> host.files.importFile("literal", source)));
            assertEquals("Hello world[日本語 😀\r\n]", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            Path copy = temporary.resolve("copy.txt");
            await(FxTestUtil.callAndWait(() -> host.files.exportFile("literal", copy)));
            assertEquals("[Hello world[日本語 😀\r\n]]", Files.readString(copy, StandardCharsets.UTF_8));
            assertTrue(FxTestUtil.callAndWait(() -> host.editor.getCurrentFile().isEmpty()));
            int conversions = host.transport.conversions.get();
            Files.write(source, new byte[]{(byte) 0xc3, 0x28});
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(() -> host.files.importFile("literal", source))));
            Files.write(source, new byte[PluginFileFormats.MAX_BYTES + 1]);
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(() -> host.files.importFile("literal", source))));
            assertEquals(conversions, host.transport.conversions.get());
            Path current = temporary.resolve("current.md");
            await(FxTestUtil.callAndWait(() -> host.editor.saveAsync(current.toFile())));
            byte[] original = Files.readAllBytes(current);
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(() -> host.files.exportFile("literal", current))));
            Path alias = temporary.resolve("alias.md"); Files.createSymbolicLink(alias, current);
            assertThrows(ExecutionException.class, () -> await(FxTestUtil.callAndWait(() -> host.files.exportFile("literal", alias))));
            assertArrayEquals(original, Files.readAllBytes(current)); assertTrue(Files.isSymbolicLink(alias));
        }
    }

    @Test void interveningEditsAndReadOnlyChangesRejectTheWholeImport() throws Exception {
        try (var host = new Host()) {
            for (boolean readOnly : List.of(false, true)) {
                host.transport.hold();
                var pending = FxTestUtil.callAndWait(() -> host.files.importText("literal", "unwanted"));
                assertTrue(host.transport.entered.await(2, TimeUnit.SECONDS));
                FxTestUtil.runAndWait(() -> {
                    if (readOnly) host.editor.getControl().setEditable(false);
                    else host.editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("newer"));
                });
                host.transport.release.countDown();
                assertThrows(ExecutionException.class, () -> await(pending));
                assertEquals("newer", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
                assertFalse(host.handle.isStopped());
            }
        }
    }

    @Test void cancellationPreventsAnImportCommit() throws Exception {
        try (var host = new Host()) {
            host.transport.hold();
            var pending = FxTestUtil.callAndWait(() -> host.files.importText("literal", "unwanted")).toCompletableFuture();
            assertTrue(host.transport.entered.await(2, TimeUnit.SECONDS));
            assertTrue(pending.cancel(false)); host.transport.release.countDown();
            host.handle.termination().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals("Hello world", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
    }

    @Test void disabledRegistrationCannotDeliverAPendingConversionOrRetainFileAccess() throws Exception {
        try (var host = new Host()) {
            host.transport.hold();
            var pending = FxTestUtil.callAndWait(() -> host.files.exportFile("literal", temporary.resolve("forbidden.txt")));
            assertTrue(host.transport.entered.await(2, TimeUnit.SECONDS));
            FxTestUtil.runAndWait(() -> host.plugins.disable("example.files"));
            host.transport.release.countDown();
            assertThrows(ExecutionException.class, () -> await(pending));
            assertFalse(Files.exists(temporary.resolve("forbidden.txt")));
            FxTestUtil.runAndWait(() -> assertThrows(IllegalStateException.class, () -> host.files.importText("literal", "unwanted")));
        }
    }

    @Test void importsNeedNoDocumentReadAndUnconsentedFormatsAreHidden() throws Exception {
        try (var host = new Host()) {
            var importer = FxTestUtil.callAndWait(() -> new EditorPlugins(host.editor, host.registry, Set.of("file.import", "document.edit")));
            var denied = FxTestUtil.callAndWait(() -> new EditorPlugins(host.editor, host.registry, Set.of("document.read")));
            try {
                assertSame(host.handle, await(FxTestUtil.callAndWait(() -> importer.enable("example.files"))));
                assertSame(host.handle, await(FxTestUtil.callAndWait(() -> denied.enable("example.files"))));
                FxTestUtil.runAndWait(() -> {
                    assertEquals(1, importer.files("example.files").formats(PluginFileFormats.Direction.IMPORT).size());
                    assertTrue(importer.files("example.files").formats(PluginFileFormats.Direction.EXPORT).isEmpty());
                    assertTrue(denied.files("example.files").formats(PluginFileFormats.Direction.IMPORT).isEmpty());
                    assertThrows(SecurityException.class, () -> denied.files("example.files").importText("literal", "no"));
                });
                await(FxTestUtil.callAndWait(() -> importer.files("example.files").importText("literal", "yes")));
                assertEquals("Hello world[yes]", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            } finally { FxTestUtil.runAndWait(() -> { importer.close(); denied.close(); }); }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1, 2, 3})
    void streamedFileOutputIsAtomicAndRejectsBadSummaryCancellationAndRevocation(int outcome) throws Exception {
        try (var host = new Host(true)) {
            Path target = temporary.resolve("stream.bin"); byte[] original = {9,8,7}; Files.write(target, original);
            host.transport.badSummary = outcome == 1;
            if (outcome >= 2) host.transport.hold();
            String before = FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText());
            var pending = FxTestUtil.callAndWait(() -> host.files.exportFile("literal", target)).toCompletableFuture();
            if (outcome >= 2) {
                assertTrue(host.transport.entered.await(3, TimeUnit.SECONDS));
                if (outcome == 2) assertTrue(pending.cancel(false));
                else FxTestUtil.runAndWait(() -> host.plugins.setExportResources(Map.of()));
                host.transport.release.countDown();
            }
            if (outcome == 0) { await(pending); assertArrayEquals(streamBytes(), Files.readAllBytes(target)); }
            else {
                assertThrows(Exception.class, () -> await(pending));
                if (outcome == 2) await(host.handle.termination());
                assertArrayEquals(original, Files.readAllBytes(target));
            }
            assertEquals(before, FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
        }
    }

    @org.junit.jupiter.params.ParameterizedTest @org.junit.jupiter.params.provider.ValueSource(ints = {0, 1, 2, 3})
    void largeSourceExportWritesTheCapturedModelAndKeepsExistingFilesOnRejection(int outcome) throws Exception {
        try (var host = new Host(true, true)) {
            String text = "Grüße 😀 日本語\n".repeat(8_000);
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new com.gluonhq.richtextarea.model.Document(text)));
            var before = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
            boolean modified = FxTestUtil.callAndWait(host.editor::isModified);
            var associated = FxTestUtil.callAndWait(host.editor::getCurrentFile);
            var selection = FxTestUtil.callAndWait(() -> host.editor.getControl().getSelection());
            // Export also works when edits are disabled.
            FxTestUtil.runAndWait(() -> host.editor.getControl().setEditable(false));
            Path target = temporary.resolve("source.json"); byte[] original = {9, 8, 7}; Files.write(target, original);
            host.transport.badSummary = outcome == 1;
            if (outcome >= 2) host.transport.hold();
            var pending = FxTestUtil.callAndWait(() -> host.files.exportFile("literal", target)).toCompletableFuture();
            if (outcome >= 2) {
                assertTrue(host.transport.entered.await(4, TimeUnit.SECONDS));
                if (outcome == 2) pending.cancel(false);
                else FxTestUtil.runAndWait(() -> host.plugins.setExportResources(Map.of()));
                host.transport.release.countDown();
            }
            if (outcome == 0) {
                await(pending);
                var exported = JSON.fromJson(Files.readString(target), PluginSourceExport.Model.class);
                assertEquals(before.getText(), exported.rawText()); assertTrue(Files.size(target) > 65536);
                assertEquals(host.transport.sourceLength, Files.size(target));
            } else {
                assertThrows(Exception.class, () -> await(pending));
                if (outcome == 2) await(host.handle.termination());
                assertArrayEquals(original, Files.readAllBytes(target));
            }
            FxTestUtil.runAndWait(() -> {
                assertSame(before, host.editor.getDocumentSnapshot()); assertEquals(modified, host.editor.isModified());
                assertEquals(associated, host.editor.getCurrentFile()); assertEquals(selection, host.editor.getControl().getSelection());
            });
        }
    }

    @Test void sourceSessionRevokesPreparedAndActiveSourceAssetAndOutputTogether() throws Exception {
        var grants = Set.of("file.export", "document.read", "content.model", "content.fields", "content.resources", "file.stream", "content.source");
        var editor = FxTestUtil.callAndWait(MarkdownEditor::new);
        var session = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, grants));
        var stage = FxTestUtil.callAndWait(() -> { var window = new Stage(); window.setScene(new Scene(editor.getControl(), 800, 500)); window.show(); return window; });
        try {
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> editor.replaceDocument(new com.gluonhq.richtextarea.model.Document("Grüße 😀\n".repeat(9_000))));
            var capture = FxTestUtil.callAndWait(() -> session.captureSourceExport("literal"));
            assertThrows(ExecutionException.class, () -> await(session.prepareSourceExport(capture, () -> true)));
            var bundle = await(session.prepareSourceExport(capture, () -> false));
            var request = bundle.request(); var read = new PluginSourceExport.Read(session.documentId(), request.revision(), request.exportId(), 0, 10);
            assertThrows(ExecutionException.class, () -> await(session.readExportSource(read)));
            session.beginSourceExport(bundle); assertEquals(10, Base64.getDecoder().decode(await(session.readExportSource(read)).data()).length);
            assertThrows(IllegalStateException.class, () -> session.beginSourceExport(bundle));
            FxTestUtil.runAndWait(() -> session.setExportAssets(Map.of()));
            assertThrows(ExecutionException.class, () -> await(session.readExportSource(read)));
            assertThrows(ExecutionException.class, () -> await(session.writeExportChunk(new PluginStreamExport.Write(session.documentId(), request.revision(), request.exportId(), 0, "AA=="))));
            assertThrows(SecurityException.class, () -> session.beginSourceExport(bundle));
            assertThrows(ExecutionException.class, () -> await(session.prepareSourceExport(capture, () -> false)));
            var fresh = FxTestUtil.callAndWait(() -> session.captureSourceExport("literal"));
            var freshBundle = await(session.prepareSourceExport(fresh, () -> false));
            session.beginSourceExport(freshBundle); session.revoke();
            assertThrows(ExecutionException.class, () -> await(session.readExportSource(read)));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    }

    @Test void modelExportsPreserveRawTextAndSelectTheMostSpecificGrantedFormat() throws Exception {
        var permissions = new HashSet<>(GRANTS);
        for (String grant : List.of("content.model", "content.fields", "content.resources")) {
            permissions.add(grant);
            try (var host = new Host(permissions, null)) {
                var original = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
                var target = temporary.resolve("copy.bin");
                await(FxTestUtil.callAndWait(() -> host.files.exportFile("literal", target)));
                String method = switch (grant) {
                    case "content.resources" -> "file.resources";
                    case "content.fields" -> "file.model.fields";
                    default -> "file.model";
                };
                assertEquals(method, Files.readString(target));
                assertEquals(original.getText(), host.transport.modelText);
                assertSame(original, FxTestUtil.callAndWait(host.editor::getDocumentSnapshot));
                assertThrows(ExecutionException.class,
                        () -> await(FxTestUtil.callAndWait(() -> host.files.exportModelBytes("unknown"))));
                if (permissions.contains("content.fields")) {
                    assertThrows(ExecutionException.class,
                            () -> await(FxTestUtil.callAndWait(() -> host.files.exportFieldModelBytes("unknown"))));
                }
                if (permissions.contains("content.resources")) {
                    assertThrows(ExecutionException.class,
                            () -> await(FxTestUtil.callAndWait(() -> host.files.exportResourceBytes("unknown"))));
                    assertArrayEquals(method.getBytes(StandardCharsets.UTF_8),
                            await(FxTestUtil.callAndWait(() -> host.files.exportResourceBytes("literal"))));
                }
            }
        }
    }

    @Test void binaryConversionSendsBytesForImportAndMarkdownForExport() throws Exception {
        var grants = new HashSet<>(GRANTS);
        grants.addAll(Set.of("content.rich", "document.format", "document.paragraphs"));
        try (var host = new Host(grants, null)) {
            byte[] binary = {0, 1, -1, 42};
            assertArrayEquals(binary, await(FxTestUtil.callAndWait(() -> host.files.exportBytes("literal"))));
            assertTrue(host.transport.binaryRequest.source().contains("**world**"));
            assertEquals("", host.transport.binaryRequest.data());
            FxTestUtil.runAndWait(() -> assertThrows(IllegalArgumentException.class,
                    () -> host.files.importBytes("literal", new byte[PluginBinaryFiles.MAX_BYTES + 1])));
            await(FxTestUtil.callAndWait(() -> host.files.importBytes("literal", binary)));
            assertArrayEquals(binary, Base64.getDecoder().decode(host.transport.binaryRequest.data()));
            assertEquals("", host.transport.binaryRequest.source());
            assertEquals("Hello world\nImported", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            var source = Files.write(temporary.resolve("source.bin"), binary);
            await(FxTestUtil.callAndWait(() -> host.files.importFile("literal", source)));
            assertEquals("Hello world\nImported\nImported",
                    FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            var target = temporary.resolve("copy.bin");
            await(FxTestUtil.callAndWait(() -> host.files.exportFile("literal", target)));
            assertArrayEquals(binary, Files.readAllBytes(target));
            assertTrue(FxTestUtil.callAndWait(() -> host.editor.getCurrentFile().isEmpty()));
        }
    }

    @Test void cancelledBinaryImportsAndResourceExportsDiscardPendingConversions() throws Exception {
        for (boolean importing : List.of(true, false)) {
            var grants = new HashSet<>(GRANTS);
            grants.addAll(importing ? Set.of("content.rich", "document.format", "document.paragraphs")
                    : Set.of("content.model", "content.fields", "content.resources"));
            try (var host = new Host(grants, null)) {
                var original = FxTestUtil.callAndWait(host.editor::getDocumentSnapshot);
                host.transport.hold();
                var pending = FxTestUtil.callAndWait(() -> importing
                        ? host.files.importBytes("literal", new byte[] {1}).toCompletableFuture()
                        : host.files.exportResourceBytes("literal").toCompletableFuture());
                assertTrue(host.transport.entered.await(3, TimeUnit.SECONDS));
                assertTrue(pending.cancel(false));
                host.transport.release.countDown();
                await(host.handle.termination());
                assertSame(original, FxTestUtil.callAndWait(host.editor::getDocumentSnapshot));
            }
        }
    }

    private static byte[] streamBytes() {
        byte[] bytes = new byte[300_001]; for (int i = 0; i < bytes.length; i++) bytes[i] = (byte)(i % 251); return bytes;
    }

    private static <T> T await(CompletionStage<T> operation) throws Exception { return operation.toCompletableFuture().get(6, TimeUnit.SECONDS); }

    private final class Host implements AutoCloseable {
        private final MarkdownEditor editor;
        private final Stage stage;
        private final Transport transport;
        private final PluginRegistry registry;
        private final EditorPlugins plugins;
        private final PluginRegistry.Handle handle;
        private final EditorPluginFiles files;
        Host() throws Exception { this(false); }
        Host(boolean stream) throws Exception { this(stream, false); }
        Host(boolean stream, boolean source) throws Exception {
            this(stream, source, null);
        }
        Host(boolean stream, boolean source, EditorPlugins.FileSelection selection) throws Exception {
            this(fileGrants(stream, source), selection);
        }
        private static Set<String> fileGrants(boolean stream, boolean source) {
            var grants = new HashSet<>(GRANTS);
            if (stream) grants.addAll(Set.of("file.stream", "content.model", "content.fields", "content.resources"));
            if (source) grants.add("content.source");
            return grants;
        }
        Host(Set<String> grants, EditorPlugins.FileSelection selection) throws Exception {
            var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
            var policy = new PluginPolicy(Map.of("publisher", key.getPublic()), Set.of("example.files"), Set.of(), grants);
            var manifest = new PluginManifest("example.files", "1", 1, "publisher", PluginPerformanceFixture.class.getName(), grants);
            byte[] jar;
            try (var bytes = new ByteArrayOutputStream(); var output = new java.util.jar.JarOutputStream(bytes)) {
                String name = PluginPerformanceFixture.class.getName().replace('.', '/') + ".class";
                output.putNextEntry(new java.util.jar.JarEntry(name));
                try (var input = PluginPerformanceFixture.class.getResourceAsStream("/" + name)) { Objects.requireNonNull(input).transferTo(output); }
                output.closeEntry(); output.finish(); jar = bytes.toByteArray();
            }
            Path archive = temporary.resolve("files.mpx");
            var metadata = JSON.toJsonTree(manifest).getAsJsonObject();
            if (grants.contains("content.rich")) metadata.addProperty("minimumApiRevision", 4);
            if (grants.contains("content.model")) metadata.addProperty("minimumApiRevision", 5);
            if (grants.contains("content.fields")) metadata.addProperty("minimumApiRevision", 6);
            if (grants.contains("content.resources")) metadata.addProperty("minimumApiRevision", 7);
            if (grants.contains("file.stream")) metadata.addProperty("minimumApiRevision", 8);
            if (grants.contains("content.source")) metadata.addProperty("minimumApiRevision", 10);
            Files.write(archive, PluginPackager.sign(metadata.toString().getBytes(StandardCharsets.UTF_8), jar, key.getPrivate()));
            var store = new PluginStore(temporary.resolve("store")); store.install(archive, policy);
            transport = new Transport();
            registry = new PluginRegistry(store, policy, verified -> transport, event -> { }, Duration.ofSeconds(4));
            editor = FxTestUtil.callAndWait(MarkdownEditor::new);
            stage = FxTestUtil.callAndWait(() -> {
                var window = new Stage(); window.setScene(new Scene(editor.getControl(), 800, 500)); window.show(); return window;
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> editor.setMarkdown("Hello **world**"));
            plugins = FxTestUtil.callAndWait(() -> selection == null ? new EditorPlugins(editor, registry, grants)
                    : new EditorPlugins(editor, registry, grants, selection));
            handle = await(FxTestUtil.callAndWait(() -> plugins.enable("example.files")));
            files = FxTestUtil.callAndWait(() -> plugins.files("example.files"));
        }
        @Override public void close() {
            transport.release.countDown();
            FxTestUtil.runAndWait(() -> { plugins.close(); stage.hide(); });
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
        private volatile boolean badSummary;
        private volatile String modelText;
        private volatile PluginBinaryFiles.Request binaryRequest;
        private volatile int sourceLength;
        private long serviceSequence;
        private final AtomicInteger conversions = new AtomicInteger();
        private volatile CountDownLatch entered = new CountDownLatch(0);
        private volatile CountDownLatch release = new CountDownLatch(0);
        private final Thread runner;
        void hold() { entered = new CountDownLatch(1); release = new CountDownLatch(1); }
        Transport() throws IOException {
            hostInput.connect(runnerOutput); runnerInput.connect(hostOutput);
            runner = new Thread(() -> {
                try {
                    for (var frame = JsonFrames.read(runnerInput); frame != null; frame = JsonFrames.read(runnerInput)) {
                        var request = frame.getAsJsonObject(); long id = request.get("id").getAsLong();
                        Object result = switch (request.get("method").getAsString()) {
                            case "activate" -> new PluginContributions(List.of());
                            case "file.formats" -> new PluginFileFormats.Catalog(List.of(new PluginFileFormats.Format(
                                    "literal", "Literal UTF-8", "txt", Set.of(PluginFileFormats.Direction.IMPORT, PluginFileFormats.Direction.EXPORT))));
                            case "file.binary" -> {
                                binaryRequest = JSON.fromJson(request.get("argument"), PluginBinaryFiles.Request.class);
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                if (binaryRequest.direction() == PluginFileFormats.Direction.EXPORT) {
                                    yield new PluginBinaryFiles.Content(null, Base64.getEncoder().encodeToString(new byte[] {0, 1, -1, 42}));
                                }
                                var paragraph = new PluginRenderers.Block(0,
                                        List.of(new PluginRenderers.Run("Imported", true, false, false, false)));
                                yield new PluginBinaryFiles.Content(new PluginDocument(
                                        List.of(new PluginDocument.Block(paragraph, null, null))), "");
                            }
                            case "file.model", "file.model.fields", "file.resources" -> {
                                String method = request.get("method").getAsString();
                                var source = request.getAsJsonObject("argument");
                                if (!method.equals("file.model")) source = source.getAsJsonObject("source");
                                if (method.equals("file.resources")) source = source.getAsJsonObject("source");
                                modelText = source.getAsJsonObject("model").get("rawText").getAsString();
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                yield new PluginModelExport.Content(Base64.getEncoder().encodeToString(method.getBytes(StandardCharsets.UTF_8)));
                            }
                            case "file.source" -> {
                                var export = JSON.fromJson(request.get("argument"), PluginSourceExport.Export.class);
                                sourceLength = export.length(); var captured = new ByteArrayOutputStream();
                                for (int offset = 0; offset < export.length(); offset += 65537) {
                                    var read = new PluginSourceExport.Read(export.documentId(), export.revision(), export.exportId(), offset,
                                            Math.min(65537, export.length() - offset));
                                    var call = new JsonObject(); call.addProperty("id", ++serviceSequence); call.addProperty("method", "document.source"); call.add("argument", JSON.toJsonTree(read));
                                    JsonFrames.write(runnerOutput, call);
                                    var chunk = JSON.fromJson(JsonFrames.read(runnerInput).getAsJsonObject().get("result"), PluginSourceExport.Chunk.class);
                                    captured.writeBytes(Base64.getDecoder().decode(chunk.data()));
                                }
                                byte[] bytes = captured.toByteArray();
                                assertEquals(export.sha256(), HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)));
                                for (int offset = 0; offset < bytes.length; offset += PluginStreamExport.MAX_CHUNK_BYTES) {
                                    var write = new PluginStreamExport.Write(export.documentId(), export.revision(), export.exportId(), offset,
                                            Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + PluginStreamExport.MAX_CHUNK_BYTES))));
                                    var call = new JsonObject(); call.addProperty("id", ++serviceSequence); call.addProperty("method", "file.writeChunk"); call.add("argument", JSON.toJsonTree(write));
                                    JsonFrames.write(runnerOutput, call);
                                    assertEquals(write.nextOffset(), JsonFrames.read(runnerInput).getAsJsonObject().get("result").getAsInt());
                                }
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                                yield new PluginStreamExport.Result(bytes.length, badSummary ? "0".repeat(64) : hash);
                            }
                            case "file.stream" -> {
                                var export = request.getAsJsonObject("argument");
                                var source = export.getAsJsonObject("source").getAsJsonObject("source");
                                byte[] bytes = streamBytes();
                                for (int offset = 0; offset < bytes.length; offset += PluginStreamExport.MAX_CHUNK_BYTES) {
                                    var write = new PluginStreamExport.Write(source.get("documentId").getAsString(), source.get("revision").getAsLong(),
                                            export.get("exportId").getAsString(), offset, Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + PluginStreamExport.MAX_CHUNK_BYTES))));
                                    var call = new JsonObject(); call.addProperty("id", ++serviceSequence); call.addProperty("method", "file.writeChunk"); call.add("argument", JSON.toJsonTree(write));
                                    JsonFrames.write(runnerOutput, call);
                                    assertEquals(write.nextOffset(), JsonFrames.read(runnerInput).getAsJsonObject().get("result").getAsInt());
                                }
                                entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
                                yield new PluginStreamExport.Result(bytes.length, badSummary ? "0".repeat(64) : hash);
                            }
                            case "file.convert" -> {
                                conversions.incrementAndGet(); entered.countDown();
                                if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Test gate timed out");
                                var argument = request.getAsJsonObject("argument");
                                assertEquals(Set.of("documentId", "formatId", "direction", "text"), argument.keySet());
                                yield new PluginFileFormats.Content("[" + argument.get("text").getAsString() + "]");
                            }
                            default -> throw new IOException("Unexpected callback");
                        };
                        JsonFrames.write(runnerOutput, response(id, result));
                    }
                } catch (Exception ignored) { /* Observable host assertions detect failed transport. */ }
            }, "editor-file-provider-transport"); runner.setDaemon(true); runner.start();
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
