package de.richmarkdown.ui;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.features.editing.EditingCommands;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.settings.ApplicationSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import javafx.event.ActionEvent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceWindowTest {
    @TempDir Path directory;
    private WorkspaceWindow workspace;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() {
        I18n.setSettingsStore(ApplicationSettings.inMemory());
        workspace = FxTestUtil.callAndWait(() -> new WorkspaceWindow(new WorkspaceSession(directory.resolve("session.properties"))));
        FxTestUtil.runAndWait(workspace::show);
    }
    @AfterEach void close() {
        FxTestUtil.runAndWait(workspace::dispose);
        FxTestUtil.hideAllWindows();
    }
    private void await(WorkspaceWindow host) {
        try { FxTestUtil.callAndWait(host::pendingFileOperations).get(30, java.util.concurrent.TimeUnit.SECONDS); }
        catch (Exception failure) { throw new AssertionError(failure); }
    }
    private void flush() { await(workspace); for (int i = 0; i < 4; i++) FxTestUtil.flushFxEvents(); }

    @Test void ribbonClicksWorkInTheShownWorkspaceAfterStartup() throws Exception {
        var failures = new java.util.concurrent.CopyOnWriteArrayList<Throwable>();
        Thread.UncaughtExceptionHandler previous = FxTestUtil.callAndWait(() -> {
            Thread thread = Thread.currentThread();
            var handler = thread.getUncaughtExceptionHandler();
            thread.setUncaughtExceptionHandler((source, failure) -> failures.add(failure));
            return handler;
        });
        try {
            FxTestUtil.runAndWait(() -> {
                workspace.restoreSession();
                var editor = workspace.activeDocument();
                editor.getCommandRegistry().setErrorHandler(failures::add);
                editor.getCommandSurface().setMode(UiMode.RIBBON);
                editor.getEditor().setMarkdown("Ribbon text");
            });
            de.richmarkdown.GuiTestSupport.pulses();
            EditorWindow editor = FxTestUtil.callAndWait(workspace::activeDocument);
            for (String id : java.util.List.of("file", "home", "insert", "review", "view", "table", "window", "help")) {
                var header = FxTestUtil.callAndWait(() -> workspace.getScene().lookup("#ribbon-tab-" + id));
                assertNotNull(header, id);
                var bounds = FxTestUtil.callAndWait(header::getBoundsInLocal);
                de.richmarkdown.GuiTestSupport.click(header, bounds.getCenterX(), bounds.getCenterY());
                FxTestUtil.runAndWait(() -> assertEquals("ribbon-tab-" + id,
                        editor.getCommandSurface().getRibbon().getTabs().getSelectionModel().getSelectedItem().getId()));
            }
            for (String id : java.util.List.of("menu.selectAll", "edit.uppercase", "menu.undo")) {
                FxTestUtil.runAndWait(() -> editor.getCommandSurface().getRibbon().selectCommand(id));
                de.richmarkdown.GuiTestSupport.pulses();
                var button = FxTestUtil.callAndWait(() -> editor.getCommandSurface().getRibbon().findControl(id));
                assertNotNull(button, id);
                var bounds = FxTestUtil.callAndWait(button::getBoundsInLocal);
                de.richmarkdown.GuiTestSupport.click(button, bounds.getCenterX(), bounds.getCenterY());
                String expected = id.equals("edit.uppercase") ? "RIBBON TEXT" : "Ribbon text";
                FxTestUtil.runAndWait(() -> assertEquals(expected, editor.getEditor().getDocumentSnapshot().getText()));
            }
            assertTrue(failures.isEmpty(), () -> "Ribbon failures: " + failures);
        } finally {
            FxTestUtil.runAndWait(() -> Thread.currentThread().setUncaughtExceptionHandler(previous));
        }
    }

    @Test void tabsKeepIndependentUndoSelectionAndReadOnlyState() {
        EditorWindow first = FxTestUtil.callAndWait(workspace::newDocument); flush();
        FxTestUtil.runAndWait(() -> first.getEditor().setMarkdown("first")); flush();
        FxTestUtil.runAndWait(() -> new EditingCommands(first.getEditor()).paste("A", false)); flush();
        EditorWindow second = FxTestUtil.callAndWait(workspace::newDocument); flush();
        FxTestUtil.runAndWait(() -> second.getEditor().setMarkdown("second")); flush();
        FxTestUtil.runAndWait(() -> {
            second.setReadOnly(true); workspace.selectRelative(-1);
            assertSame(first, workspace.activeDocument()); assertFalse(first.isReadOnly());
            first.getEditorControl().getActionFactory().undo().execute(new ActionEvent());
        }); flush();
        FxTestUtil.runAndWait(() -> {
            assertEquals("first", first.getEditor().getDocumentSnapshot().getText());
            assertEquals("second", second.getEditor().getDocumentSnapshot().getText());
            workspace.selectRelative(1); assertSame(second, workspace.activeDocument()); assertTrue(second.isReadOnly());
        });
    }
    @Test void cancelledClosePreservesDirtyTabAndWorkspace() {
        EditorWindow editor = FxTestUtil.callAndWait(workspace::newDocument); flush();
        FxTestUtil.runAndWait(() -> new EditingCommands(editor.getEditor()).paste("unsaved", false)); flush();
        FxTestUtil.runAndWait(() -> {
            editor.setConfirmationHandler((title, message) -> false);
            assertFalse(workspace.closeActive()); assertEquals(1, workspace.documentCount());
            assertFalse(workspace.closeWorkspace()); assertSame(editor, workspace.activeDocument());
            assertEquals("unsaved", editor.getEditor().getDocumentSnapshot().getText());
            editor.setConfirmationHandler((title, message) -> true);
            assertTrue(workspace.closeActive()); assertEquals(1, workspace.documentCount());
            assertNotSame(editor, workspace.activeDocument());
        });
    }
    @Test void fileTabsDeduplicateRestoreSessionAndReopenClosed() throws Exception {
        Path first = directory.resolve("first.md"); Path second = directory.resolve("second.md");
        Files.writeString(first, "first"); Files.writeString(second, "second");
        EditorWindow original = FxTestUtil.callAndWait(() -> workspace.openFile(first.toFile())); flush();
        FxTestUtil.runAndWait(() -> assertSame(original, workspace.openFile(first.toFile()))); flush();
        EditorWindow other = FxTestUtil.callAndWait(() -> workspace.openFile(second.toFile())); flush();
        FxTestUtil.runAndWait(() -> {
            assertEquals(2, workspace.documentCount()); other.setReadOnly(true);
            assertEquals(2, workspace.captureSession().entries().size());
            assertTrue(workspace.closeActive()); assertEquals(1, workspace.documentCount());
            workspace.reopenClosed(); assertEquals(2, workspace.documentCount());
        });
        flush();
        FxTestUtil.runAndWait(() -> {
            workspace.activeDocument().setReadOnly(true);
            assertTrue(workspace.closeWorkspace());
        });
        WorkspaceWindow restored = FxTestUtil.callAndWait(() -> new WorkspaceWindow(new WorkspaceSession(directory.resolve("session.properties"))));
        try {
            FxTestUtil.runAndWait(() -> { restored.show(); restored.restoreSession(); }); await(restored); flush();
            FxTestUtil.runAndWait(() -> {
                assertEquals(2, restored.documentCount());
                assertEquals(second.toFile(), restored.activeDocument().getCurrentFile());
                assertTrue(restored.activeDocument().isReadOnly());
            });
        } finally { FxTestUtil.runAndWait(restored::dispose); }
    }
    @Test void projectSnapshotsReuseExistingTabsPreserveDirtyTextAndTrackOriginalDiskContent() throws Exception {
        var path = Files.writeString(directory.resolve("project.md"), "project");
        var source = new com.gluonhq.richtextarea.model.Document("project");
        var fingerprint = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(Files.readAllBytes(path)));
        FxTestUtil.runAndWait(() -> workspace.openProjectMarkdown(path.toFile(), source, fingerprint, 2));
        flush();
        var project = FxTestUtil.callAndWait(workspace::activeDocument);
        FxTestUtil.runAndWait(() -> {
            assertEquals(path.toFile(), project.getCurrentFile());
            assertTrue(project.getTitle().contains(path.getFileName().toString()));
            assertEquals(project.getTitle(), workspace.getTitle());
            assertEquals("project", project.getEditor().getDocumentSnapshot().getText());
            assertEquals(2, project.getEditor().getInternalCaretPosition());
            workspace.newDocument();
            workspace.openProjectMarkdown(path.toFile(), source, fingerprint, 5);
            assertSame(project, workspace.activeDocument());
            assertEquals(2, workspace.documentCount());
            assertEquals(5, project.getEditor().getInternalCaretPosition());
            project.getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document("unsaved"));
            workspace.openProjectMarkdown(path.toFile(), source, fingerprint, 1);
            assertEquals("unsaved", project.getEditor().getDocumentSnapshot().getText());
            workspace.applyExternalChange(project, path, "project");
            assertSame(project.getChrome(), project.getEditorRoot().getTop());
        });
        var allowed = FxTestUtil.callAndWait(() -> workspace.confirmExternalOverwriteAsync(project, path.toFile()));
        assertTrue(allowed.get(5, java.util.concurrent.TimeUnit.SECONDS));
    }

    @Test void externalChangeNoticeCanBeDismissedWithoutBypassingOverwriteProtection() throws Exception {
        var path = Files.writeString(directory.resolve("external.md"), "initial");
        var editor = FxTestUtil.callAndWait(() -> workspace.openFile(path.toFile()));
        flush();
        FxTestUtil.runAndWait(() -> {
            workspace.applyExternalChange(editor, directory.resolve("other.md"), "unrelated");
            assertSame(editor.getChrome(), editor.getEditorRoot().getTop());
            assertTrue(workspace.confirmExternalOverwrite(editor, path.toFile()));
            assertTrue(workspace.confirmExternalOverwrite(editor, directory.resolve("other.md").toFile()));
        });
        Files.writeString(path, "external");
        GuiTestSupport.awaitCondition(() -> editor.getEditorRoot().getTop() != editor.getChrome(),
                "The file watcher must surface the external edit");
        FxTestUtil.runAndWait(() -> {
            var notice = (HBox) ((VBox) editor.getEditorRoot().getTop()).getChildren().getLast();
            ((Button) notice.getChildren().getLast()).fire();
            assertSame(editor.getChrome(), editor.getEditorRoot().getTop());
        });
        var denied = FxTestUtil.callAndWait(() -> workspace.confirmExternalOverwriteAsync(editor, path.toFile()));
        answerOverwrite(ButtonType.CANCEL);
        assertFalse(denied.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("external", Files.readString(path));
        var confirmed = FxTestUtil.callAndWait(() -> workspace.confirmExternalOverwriteAsync(editor, path.toFile()));
        answerOverwrite(ButtonType.YES);
        assertTrue(confirmed.get(5, java.util.concurrent.TimeUnit.SECONDS));
        FxTestUtil.runAndWait(() -> {
            workspace.applyExternalChange(editor, path, "external");
            var notice = (HBox) ((VBox) editor.getEditorRoot().getTop()).getChildren().getLast();
            ((Button) notice.getChildren().get(1)).fire();
        });
        flush();
        FxTestUtil.runAndWait(() -> {
            assertEquals("external", editor.getEditor().getDocumentSnapshot().getText());
            assertSame(editor.getChrome(), editor.getEditorRoot().getTop());
        });
        Files.delete(path);
        GuiTestSupport.awaitCondition(() -> editor.getEditorRoot().getTop() != editor.getChrome(),
                "Deletion must be reported");
        var missing = FxTestUtil.callAndWait(() -> workspace.confirmExternalOverwriteAsync(editor, path.toFile()));
        answerOverwrite(ButtonType.CANCEL);
        assertFalse(missing.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertFalse(Files.exists(path));
    }

    private void answerOverwrite(ButtonType answer) throws Exception {
        GuiTestSupport.awaitCondition(() -> overwritePrompt() != null, "External overwrite confirmation");
        FxTestUtil.runAndWait(() -> ((Button) overwritePrompt().lookupButton(answer)).fire());
    }

    private static DialogPane overwritePrompt() {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(dialog -> dialog.getButtonTypes().contains(ButtonType.YES)).findFirst().orElse(null);
    }

    @Test void closingATabInvalidatesAnInFlightOverwriteAndLateWatcherCallbacks() throws Exception {
        var path = Files.writeString(directory.resolve("closing.md"), "original");
        var original = FxTestUtil.callAndWait(() -> workspace.openFile(path.toFile()));
        flush();
        Files.writeString(path, "changed");
        var decision = FxTestUtil.callAndWait(() -> {
            var pending = workspace.confirmExternalOverwriteAsync(original, path.toFile());
            assertTrue(workspace.closeActive());
            assertThrows(SecurityException.class, () -> workspace.focusDocument(original));
            workspace.applyExternalChange(original, path, "latest");
            assertSame(original.getChrome(), original.getEditorRoot().getTop());
            assertNull(overwritePrompt());
            return pending;
        });
        assertFalse(decision.get(5, java.util.concurrent.TimeUnit.SECONDS));
        assertEquals("changed", Files.readString(path));
        FxTestUtil.runAndWait(() -> {
            assertNull(overwritePrompt());
            var draft = workspace.activeDocument();
            assertNotSame(original, draft);
            assertTrue(workspace.confirmExternalOverwrite(draft, path.toFile()));
            assertTrue(workspace.confirmExternalOverwriteAsync(draft, path.toFile()).join());
            assertEquals(java.util.List.of(draft), workspace.openDocuments());
            assertSame(workspace.pluginDocuments(), workspace.pluginDocuments());
            assertThrows(UnsupportedOperationException.class, () -> workspace.pluginDocuments().clear());
        });
        assertThrows(IllegalStateException.class, workspace::openDocuments);
        assertThrows(IllegalStateException.class, () -> workspace.focusDocument(original));
    }

    @Test void pluginMembershipNotifiesListenersUntilRemovedThroughThePublicView() {
        FxTestUtil.runAndWait(() -> {
            var membership = workspace.pluginDocuments();
            var snapshots = new java.util.ArrayList<java.util.List<EditorWindow>>();
            javafx.collections.ListChangeListener<EditorWindow> listener =
                    change -> snapshots.add(java.util.List.copyOf(change.getList()));
            membership.addListener(listener);
            var first = workspace.newDocument();
            var second = workspace.newDocument();
            assertThrows(UnsupportedOperationException.class, () -> membership.remove(first));
            assertTrue(workspace.closeActive());
            workspace.pluginDocuments().removeListener(listener);
            workspace.newDocument();
            assertEquals(java.util.List.of(java.util.List.of(first), java.util.List.of(first, second),
                    java.util.List.of(first)), snapshots);
        });
    }

    @Test void pluginTargetFollowsFocusedDocumentAndIgnoresDockFocus() {
        var first = FxTestUtil.callAndWait(workspace::newDocument);
        var second = FxTestUtil.callAndWait(workspace::newDocument);
        flush();
        FxTestUtil.runAndWait(() -> {
            assertSame(second, workspace.pluginTargetProperty().get());
            assertTrue(workspace.showSideBySide());
            workspace.getScene().getRoot().applyCss();
            workspace.getScene().getRoot().layout();
            first.getEditorControl().requestFocus();
            assertSame(first, workspace.pluginTargetProperty().get());
            var dock = new javafx.scene.control.TextField();
            ((javafx.scene.layout.BorderPane) workspace.getScene().getRoot()).setRight(dock);
            dock.requestFocus();
            assertSame(first, workspace.pluginTargetProperty().get());
            workspace.closeSideBySide();
            assertSame(second, workspace.pluginTargetProperty().get());
            assertTrue(workspace.closeActive());
            assertEquals(java.util.List.of(first), workspace.pluginDocuments());
            assertSame(first, workspace.pluginTargetProperty().get());
        });
    }

    @Test void splitViewReusesDocumentsAndReturnsThemToTabs() {
        EditorWindow first = FxTestUtil.callAndWait(workspace::newDocument); flush();
        EditorWindow second = FxTestUtil.callAndWait(workspace::newDocument); flush();
        FxTestUtil.runAndWait(() -> {
            assertTrue(workspace.showSideBySide()); assertTrue(workspace.isSideBySide());
            assertEquals(2, workspace.documentCount());
            assertFalse(first.getEditor().isModified()); assertFalse(second.getEditor().isModified());
            workspace.closeSideBySide(); assertFalse(workspace.isSideBySide());
            workspace.showSideBySide(); workspace.selectRelative(-1);
            assertFalse(workspace.isSideBySide()); assertSame(first, workspace.activeDocument());
            assertTrue(workspace.closeActive()); assertEquals(1, workspace.documentCount());
            assertFalse(workspace.showSideBySide());
        });
    }

    @Test void startupRestoresFilesBeforeTheHostIsShown() throws Exception {
        Path first = directory.resolve("startup.md"); Files.writeString(first, "# Startup\n\nbody");
        var session = new WorkspaceSession(directory.resolve("startup.properties"));
        session.save(new WorkspaceSession.State(java.util.List.of(new WorkspaceSession.Entry(first.toString(), 0, 0, false)), 0));
        WorkspaceWindow hidden = FxTestUtil.callAndWait(() -> new WorkspaceWindow(session));
        try {
            FxTestUtil.runAndWait(hidden::restoreSession); await(hidden); flush();
            FxTestUtil.runAndWait(() -> {
                assertEquals(1, hidden.documentCount());
                assertEquals(1, hidden.captureSession().entries().size());
                assertTrue(hidden.activeDocument().getEditor().getMarkdownSource().contains("Startup"));
            });
        } finally { FxTestUtil.runAndWait(hidden::dispose); }
    }

    @Test void restoreKeepsTheActiveFileWhenEarlierFilesWereDeleted() throws Exception {
        Path active = directory.resolve("active.md"), later = directory.resolve("later.md");
        Files.writeString(active, "active"); Files.writeString(later, "later");
        var session = new WorkspaceSession(directory.resolve("filtered-session.properties"));
        session.save(new WorkspaceSession.State(java.util.List.of(
                new WorkspaceSession.Entry(directory.resolve("deleted.md").toString(), 0, 0, false),
                new WorkspaceSession.Entry(active.toString(), 0, 0, true),
                new WorkspaceSession.Entry(later.toString(), 0, 0, false)), 1));
        WorkspaceWindow restored = FxTestUtil.callAndWait(() -> new WorkspaceWindow(session));
        try {
            FxTestUtil.runAndWait(() -> { restored.show(); restored.restoreSession(); }); await(restored); flush();
            FxTestUtil.runAndWait(() -> {
                assertEquals(2, restored.documentCount());
                assertEquals(active.toFile(), restored.activeDocument().getCurrentFile());
                assertTrue(restored.activeDocument().isReadOnly());
                assertEquals(0, restored.captureSession().active());
            });
        } finally { FxTestUtil.runAndWait(() -> { restored.dispose(); restored.close(); }); }
    }


    @Test void documentCommandsNavigateSplitAndCloseTabs() {
        var first = FxTestUtil.callAndWait(workspace::newDocument);
        flush();
        FxTestUtil.runAndWait(() -> FeatureMenus.newFromMarkdown(first, "Second"));
        flush();
        FxTestUtil.runAndWait(() -> {
            var second = workspace.activeDocument();
            assertNotSame(first, second);
            assertEquals(2, workspace.documentCount());
            var commands = second.getCommandRegistry();
            assertTrue(commands.execute("tabs.previous"));
            assertSame(first, workspace.activeDocument());
            var firstCommands = first.getCommandRegistry();
            assertTrue(firstCommands.execute("tabs.next"));
            assertSame(second, workspace.activeDocument());
            assertTrue(commands.execute("tabs.sideBySide"));
            assertTrue(workspace.isSideBySide());
            assertTrue(commands.execute("tabs.closeSideView"));
            assertFalse(workspace.isSideBySide());
            assertTrue(commands.execute("tabs.reopenClosed"));
            assertEquals(2, workspace.documentCount());
            assertTrue(first.getCommandRegistry().execute("tabs.close"));
            assertEquals(1, workspace.documentCount());
        });
    }
}
