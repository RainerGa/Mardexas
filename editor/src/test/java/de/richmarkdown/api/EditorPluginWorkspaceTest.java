/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.plugins.*;
import de.richmarkdown.ui.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class EditorPluginWorkspaceTest {
    @TempDir Path temporary;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    private static PluginWorkspace.Request request(EditorPluginSession session, PluginWorkspace.Operation operation, String target, String path, String content) {
        return new PluginWorkspace.Request(session.documentId(), operation, target, path, content, 0);
    }
    @Test void windowInspectionResultTabsCommandsAndRevocation() throws Exception {
        var workspace = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var window = FxTestUtil.callAndWait(() -> workspace.activeDocument() == null ? workspace.newDocument() : workspace.activeDocument());
        FxTestUtil.runAndWait(workspace::show);
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> window.getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document("Source")));
        GuiTestSupport.pulses();
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(window.getEditor(), Set.of("workspace.documents", "workspace.tabs", "host.commands.navigation"), view -> { });
            value.setWorkspace(window, Map.of()); return value;
        });
        try {
            var initial = session.workspace(request(session, PluginWorkspace.Operation.LIST, "", "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(1, initial.documents().size());
            var created = session.workspace(request(session, PluginWorkspace.Operation.NEW_TAB, "", "", "Result")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            assertEquals("Result", session.workspace(request(session, PluginWorkspace.Operation.READ_DOCUMENT, created.target(), "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS).content());
            assertThrows(ExecutionException.class, () -> session.executeHostCommand(new HostCommand(session.documentId(), "menu.selectAll", Map.of())).toCompletableFuture().get(5, TimeUnit.SECONDS));
            session.workspace(request(session, PluginWorkspace.Operation.FOCUS, initial.documents().getFirst().id(), "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(session.executeHostCommand(new HostCommand(session.documentId(), "menu.selectAll", Map.of())).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> session.workspace(request(session, PluginWorkspace.Operation.READ_DOCUMENT, "foreign", "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS));
            session.revoke();
            assertThrows(ExecutionException.class, () -> session.workspace(request(session, PluginWorkspace.Operation.LIST, "", "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); workspace.dispose(); workspace.hide(); }); }
    }
    @Test void documentPagingRespectsSurrogatePairsAndRejectsClosedTargetsAndReadOnlyCommands() throws Exception {
        var host = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var origin = FxTestUtil.callAndWait(() -> {
            host.show();
            return host.newDocument();
        });
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(origin.getEditor(), Set.of("workspace.documents",
                    "workspace.tabs", "host.commands.editing"));
            value.setWorkspace(origin, Map.of());
            return value;
        });
        try {
            String text = "a".repeat(65535) + "😀end";
            var created = session.workspace(request(session, PluginWorkspace.Operation.NEW_TAB, "", "", text))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            var first = session.workspace(request(session, PluginWorkspace.Operation.READ_DOCUMENT,
                    created.target(), "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertFalse(first.eof());
            assertEquals(65535, first.nextOffset());
            var next = new PluginWorkspace.Request(session.documentId(), PluginWorkspace.Operation.READ_DOCUMENT,
                    created.target(), "", "", first.nextOffset());
            var last = session.workspace(next).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(last.eof());
            assertEquals(text, first.content() + last.content());
            assertEquals(text.length(), last.nextOffset());
            for (int offset : List.of(65536, text.length() + 1)) {
                var invalid = new PluginWorkspace.Request(session.documentId(), PluginWorkspace.Operation.READ_DOCUMENT,
                        created.target(), "", "", offset);
                var failure = assertThrows(ExecutionException.class,
                        () -> session.workspace(invalid).toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            }
            FxTestUtil.runAndWait(() -> {
                host.activeDocument().setConfirmationHandler((title, message) -> true);
                assertTrue(host.closeActive());
                assertSame(origin, host.activeDocument());
                origin.setReadOnly(true);
            });
            var closed = assertThrows(ExecutionException.class,
                    () -> session.workspace(next).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(SecurityException.class, closed.getCause());
            var command = new HostCommand(session.documentId(), "edit.uppercase", Map.of());
            var denied = assertThrows(ExecutionException.class,
                    () -> session.executeHostCommand(command).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(SecurityException.class, denied.getCause());
            assertEquals("", FxTestUtil.callAndWait(() -> origin.getEditor().getDocumentSnapshot().getText()));
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); host.dispose(); host.hide(); });
        }
    }

    @Test void standaloneHostProvidesItsOwnDocumentButCannotCreateWorkspaceTabs() throws Exception {
        var window = FxTestUtil.callAndWait(EditorWindow::new);
        var session = FxTestUtil.callAndWait(() -> {
            window.show();
            return new EditorPluginSession(window.getEditor(), Set.of("workspace.documents", "workspace.tabs"));
        });
        try {
            var list = request(session, PluginWorkspace.Operation.LIST, "", "", "");
            var unavailable = assertThrows(ExecutionException.class,
                    () -> session.workspace(list).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(UnsupportedOperationException.class, unavailable.getCause());
            FxTestUtil.runAndWait(() -> session.setWorkspace(window, Map.of()));
            var documents = session.workspace(list).toCompletableFuture().get(5, TimeUnit.SECONDS).documents();
            assertEquals(1, documents.size());
            assertEquals(FxTestUtil.callAndWait(window::getTitle), documents.getFirst().title());
            var focus = request(session, PluginWorkspace.Operation.FOCUS, documents.getFirst().id(), "", "");
            assertEquals(documents.getFirst().id(), session.workspace(focus).toCompletableFuture()
                    .get(5, TimeUnit.SECONDS).target());
            var create = request(session, PluginWorkspace.Operation.NEW_TAB, "", "", "draft");
            var denied = assertThrows(ExecutionException.class,
                    () -> session.workspace(create).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(UnsupportedOperationException.class, denied.getCause());
        } finally {
            FxTestUtil.runAndWait(() -> { session.close(); window.disposeFeatures(); window.hide(); });
        }
    }

    @Test void fileGrantsRootRevocationAndLiteralSnapshotOpening() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("shared"));
        Files.writeString(root.resolve("note.md"), "![literal](https://example.invalid/image)\nText 😀");
        var workspace = FxTestUtil.callAndWait(WorkspaceWindow::new);
        var window = FxTestUtil.callAndWait(() -> workspace.activeDocument() == null ? workspace.newDocument() : workspace.activeDocument());
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(window.getEditor(), Set.of("workspace.documents", "workspace.tabs", "workspace.files.read", "workspace.files.write"), view -> { });
            value.setWorkspace(window, Map.of("project", root)); return value;
        });
        try {
            if (!secureDirectoryStreamsAvailable(root)) {
                for (var operation : List.of(PluginWorkspace.Operation.READ_FILE,
                        PluginWorkspace.Operation.WRITE_FILE, PluginWorkspace.Operation.OPEN_FILE)) {
                    String content = operation == PluginWorkspace.Operation.WRITE_FILE ? "T0s=" : "";
                    var denied = assertThrows(ExecutionException.class, () -> session.workspace(
                            request(session, operation, "project", "note.md", content))
                            .toCompletableFuture().get(5, TimeUnit.SECONDS));
                    assertInstanceOf(java.io.IOException.class, denied.getCause());
                    assertEquals("Secure directory traversal unavailable", denied.getCause().getMessage());
                }
                assertEquals("![literal](https://example.invalid/image)\nText 😀", Files.readString(root.resolve("note.md")));
                return;
            }
            var read = session.workspace(request(session, PluginWorkspace.Operation.READ_FILE, "project", "note.md", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Files.readString(root.resolve("note.md")), new String(Base64.getDecoder().decode(read.content()), java.nio.charset.StandardCharsets.UTF_8));
            session.workspace(request(session, PluginWorkspace.Operation.WRITE_FILE, "project", "result", "T0s=")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals("OK", Files.readString(root.resolve("result")));
            var opened = session.workspace(request(session, PluginWorkspace.Operation.OPEN_FILE, "project", "note.md", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            var document = session.workspace(request(session, PluginWorkspace.Operation.READ_DOCUMENT, opened.target(), "", "")).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(Files.readString(root.resolve("note.md")), document.content());
            Files.writeString(root.resolve("project.markdown"), "**First**\r\n\r\nSecond 😀");
            Files.writeString(root.resolve("ignore.txt"), "plain");
            var listed = session.workspace(request(session, PluginWorkspace.Operation.LIST_MARKDOWN, "project", "", ""))
                    .toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertTrue(listed.eof());
            assertEquals(Set.of("note.md", "project.markdown"), Set.of(listed.content().split("\n")));
            var request = new PluginWorkspace.Request(session.documentId(), PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN,
                    "project", "project.markdown", "", 3);
            session.workspace(request).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var target = workspace.activeDocument();
                assertEquals(root.resolve("project.markdown").toFile(), target.getCurrentFile());
                assertTrue(target.getEditor().getDocumentSnapshot().getText().startsWith("First"));
                assertTrue(target.getEditor().getDocumentSnapshot().getText().endsWith("Second 😀"));
                assertFalse(target.getEditor().isModified());
            });
            int count = FxTestUtil.callAndWait(workspace::documentCount);
            session.workspace(request).toCompletableFuture().get(5, TimeUnit.SECONDS);
            assertEquals(count, FxTestUtil.callAndWait(workspace::documentCount));
            Files.writeString(root.resolve("large.md"), "x".repeat(262145));
            var large = new PluginWorkspace.Request(session.documentId(), PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN,
                    "project", "large.md", "", 1);
            var failure = assertThrows(ExecutionException.class,
                    () -> session.workspace(large).toCompletableFuture().get(5, TimeUnit.SECONDS));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertEquals(count, FxTestUtil.callAndWait(workspace::documentCount));
            FxTestUtil.runAndWait(() -> session.setWorkspace(window, Map.of()));
            assertThrows(ExecutionException.class, () -> session.workspace(request(session, PluginWorkspace.Operation.READ_FILE, "project", "note.md", "")).toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); workspace.dispose(); workspace.hide(); }); }
    }
    @Test void interactivePreviewActionsAreRevisionBoundAndClosedOnRevocation() throws Exception {
        var window = FxTestUtil.callAndWait(EditorWindow::new);
        FxTestUtil.runAndWait(window::show); GuiTestSupport.pulses();
        var events = new java.util.concurrent.CopyOnWriteArrayList<UiEvent>();
        var session = FxTestUtil.callAndWait(() -> {
            var value = new EditorPluginSession(window.getEditor(), Set.of("preview.render.v2", "document.read"), view -> { });
            value.setPreviewHandler(event -> { events.add(event); return CompletableFuture.completedFuture(null); }); return value;
        });
        try {
            var snapshot = session.readDocument(session.documentId()).toCompletableFuture().get(5, TimeUnit.SECONDS);
            var preview = new PluginRenderersV2.Preview(session.documentId(), snapshot.revision(), "preview", "Revision preview",
                    UiNode.leaf("toggle", UiNode.Kind.CHECK_BOX, "Done", "false"));
            session.showInteractivePreview(preview).toCompletableFuture().get(5, TimeUnit.SECONDS);
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> previewCheckBox().fire());
            GuiTestSupport.awaitCondition(() -> events.size() == 1, "Preview action must reach the plugin callback");
            assertEquals("true", events.getFirst().values().get("toggle"));
            FxTestUtil.runAndWait(() -> window.getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document("Changed")));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> previewCheckBox().fire());
            GuiTestSupport.awaitCondition(() -> javafx.stage.Window.getWindows().stream().noneMatch(EditorPluginWorkspaceTest::isPreview), "Stale action must close the preview");
            assertEquals(1, events.size(), "Stale preview must not dispatch");
            var current = session.readDocument(session.documentId()).toCompletableFuture().get(5, TimeUnit.SECONDS);
            session.showInteractivePreview(new PluginRenderersV2.Preview(session.documentId(), current.revision(), "preview", "Revision preview", preview.root())).toCompletableFuture().get(5, TimeUnit.SECONDS);
            session.revoke(); GuiTestSupport.pulses();
            assertThrows(ExecutionException.class, () -> session.showInteractivePreview(preview).toCompletableFuture().get(5, TimeUnit.SECONDS));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); window.disposeFeatures(); window.hide(); }); }
    }
    private static javafx.scene.control.CheckBox previewCheckBox() {
        return javafx.stage.Window.getWindows().stream().filter(EditorPluginWorkspaceTest::isPreview).map(window -> window.getScene().getRoot().lookup(".check-box"))
                .filter(javafx.scene.control.CheckBox.class::isInstance).map(javafx.scene.control.CheckBox.class::cast).findFirst().orElseThrow();
    }
    private static boolean isPreview(javafx.stage.Window window) {
        return window instanceof javafx.stage.Stage stage && stage.isShowing() && "Revision preview".equals(stage.getTitle());
    }
    @Test void markdownReplacementRequiresActualTableAndLinkGrants() throws Exception {
        var window = FxTestUtil.callAndWait(EditorWindow::new);
        FxTestUtil.runAndWait(window::show); GuiTestSupport.pulses();
        var grants = Set.of("markdown.render.v2", "document.read", "document.edit", "document.format", "document.paragraphs");
        var session = FxTestUtil.callAndWait(() -> new EditorPluginSession(window.getEditor(), grants, view -> { }));
        try {
            var source = FxTestUtil.callAndWait(() -> {
                var original = window.getEditor().getDocumentSnapshot();
                return new EditorPluginSession.RenderSource(session.captureV2Render("markdown.render.v2", original), original);
            });
            var style = com.gluonhq.richtextarea.model.TextDecoration.builder().presets().build();
            var paragraph = com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets()
                    .tableDecoration(new com.gluonhq.richtextarea.model.TableDecoration(1, 1)).build();
            var table = new com.gluonhq.richtextarea.model.Document("x\n", List.of(
                    new com.gluonhq.richtextarea.model.DecorationModel(0, 2, style, paragraph)), 0);
            var linked = new com.gluonhq.richtextarea.model.Document("x", List.of(
                    new com.gluonhq.richtextarea.model.DecorationModel(0, 1,
                            com.gluonhq.richtextarea.model.TextDecoration.builder().presets().url("https://example.org").build(),
                            com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build())), 0);
            for (var rendered : List.of(table, linked)) {
                var denied = assertThrows(ExecutionException.class, () -> session.applyRenderedV2(source, rendered, grants).toCompletableFuture().get(5, TimeUnit.SECONDS));
                assertInstanceOf(SecurityException.class, denied.getCause());
            }
            assertSame(source.document(), FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot()));
        } finally { FxTestUtil.runAndWait(() -> { session.close(); window.disposeFeatures(); window.hide(); }); }
    }
    @Test void secureFilesRejectLinksAndReplaceWithoutFollowingHardlinks() throws Exception {
        Path root = Files.createDirectory(temporary.resolve("root"));
        Path outside = temporary.resolve("outside"); Files.writeString(outside, "private");
        Files.writeString(root.resolve("inside"), "allowed");
        if (!secureDirectoryStreamsAvailable(root)) {
            var read = assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.read(root, "inside", 0, 64));
            var write = assertThrows(java.io.IOException.class, () ->
                    PluginWorkspaceFiles.write(root, "inside", new byte[]{42}, this, () -> { }));
            assertEquals("Secure directory traversal unavailable", read.getMessage());
            assertEquals(read.getMessage(), write.getMessage());
            assertEquals("allowed", Files.readString(root.resolve("inside")));
            return;
        }
        assertEquals("allowed", new String(PluginWorkspaceFiles.read(root, "inside", 0, 64), java.nio.charset.StandardCharsets.UTF_8));
        Files.createSymbolicLink(root.resolve("link"), outside);
        Files.createSymbolicLink(root.resolve("directory"), temporary);
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.read(root, "link", 0, 64));
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.read(root, "directory/outside", 0, 64));
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.write(root, "link", new byte[]{1}, this, () -> { }));
        Files.createLink(root.resolve("hardlink"), outside);
        PluginWorkspaceFiles.write(root, "hardlink", new byte[]{42}, this, () -> { });
        assertEquals("private", Files.readString(outside));
        assertEquals(42, Files.readAllBytes(root.resolve("hardlink"))[0]);
        assertThrows(SecurityException.class, () -> PluginWorkspaceFiles.write(root, "inside", new byte[]{42}, this, () -> { throw new SecurityException("revoked"); }));
        assertEquals("allowed", Files.readString(root.resolve("inside")));
        try (var files = Files.list(root)) { assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".plugin-"))); }
        assertThrows(IllegalArgumentException.class, () -> PluginWorkspaceFiles.read(root, "../outside", 0, 64));
    }

    private static boolean secureDirectoryStreamsAvailable(Path path) throws java.io.IOException {
        try (var stream = Files.newDirectoryStream(path.toAbsolutePath().getRoot())) {
            return stream instanceof java.nio.file.SecureDirectoryStream<?>;
        }
    }

    @Test void workspaceFileLimitsAndIncompleteListingsAreReported() throws Exception {
        if (!secureDirectoryStreamsAvailable(temporary)) {
            assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.markdownFiles(temporary, () -> { }));
            return;
        }
        var root = Files.createDirectory(temporary.resolve("files"));
        assertThrows(NoSuchFileException.class, () -> PluginWorkspaceFiles.read(root, "missing.md", 0, 64));
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.write(root, "large.md",
                new byte[65537], this, () -> { }));
        assertFalse(Files.exists(root.resolve("large.md")));
        Files.writeString(root.resolve("small.md"), "data");
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.read(root, "small.md", 5, 64));
        assertArrayEquals(new byte[0], PluginWorkspaceFiles.read(root, "small.md", 4, 64));
        assertThrows(java.io.IOException.class, () -> PluginWorkspaceFiles.read(root, "a/".repeat(128) + "b.md", 0, 64));
        var deep = Files.createDirectories(root.resolve("nested/".repeat(16)));
        Files.writeString(deep.resolve("hidden.md"), "data");
        var listing = PluginWorkspaceFiles.markdownFiles(root, () -> { });
        assertFalse(listing.complete());
        assertEquals(List.of("small.md"), listing.paths());
        for (int i = 0; i < 260; i++) Files.createFile(root.resolve(i + ".md"));
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        listing = PluginWorkspaceFiles.markdownFiles(root, checks::incrementAndGet);
        assertEquals(256, listing.paths().size());
        assertFalse(listing.complete());
        assertTrue(checks.get() >= 4);
    }
}
