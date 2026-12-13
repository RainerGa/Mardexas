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
}
