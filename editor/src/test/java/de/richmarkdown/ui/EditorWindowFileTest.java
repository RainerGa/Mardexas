/*
 * Copyright (C) 2026 Rainer Garbotz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.richmarkdown.ui;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.stage.Window;
import javafx.scene.control.MenuBar;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TDD Phase 5: Datei-Operationen und Dirty-Check im EditorWindow
 * (PROJEKTPLAN 5.2, 7.1).
 */
class EditorWindowFileTest {

    @TempDir
    Path tempDir;
    private final java.util.List<EditorWindow> windows = new java.util.ArrayList<>();

    @BeforeAll
    static void initToolkit() throws Exception {
        FxTestUtil.startToolkit();
        I18n.setSettingsStore(ApplicationSettings.inMemory());
        I18n.setCurrentLanguage("de");
        I18n.setDocumentStructureEnabled(false);
        I18n.setLineNumbersEnabled(false);
    }

    @AfterEach
    void tearDown() {
        FxTestUtil.hideAllWindows();
    }

    private static final class FileWindow extends EditorWindow {
        private File open;
        private File save;
        private int openRequests;
        private RuntimeException chooserFailure;

        @Override protected File chooseFileToOpen() {
            openRequests++;
            if (chooserFailure != null) throw chooserFailure;
            return open;
        }

        @Override protected File chooseFileToSave() {
            return save;
        }
    }

    private FileWindow newWindow() {
        FileWindow window = FxTestUtil.callAndWait(() -> {
            FileWindow created = new FileWindow();
            // Anzeige ist nötig, damit der Skin (und damit die Tastaturverarbeitung)
            // aktiviert wird; nach jedem Test werden die Fenster versteckt
            created.show();
            return created;
        });
        // Standard: Änderungen verwerfen bestätigen (injizierbar, damit kein
        // modaler Dialog den FX-Thread blockiert)
        window.setConfirmationHandler((title, message) -> true);
        windows.add(window);
        return window;
    }

    private void type(EditorWindow window, String text) {
        FxTestUtil.runAndWait(() -> {
            var rta = window.getEditorControl();
            for (char c : text.toCharArray()) {
                rta.fireEvent(new KeyEvent(KeyEvent.KEY_TYPED, String.valueOf(c), "",
                        KeyCode.UNDEFINED, false, false, false, false));
            }
        });
    }

    private void pressEnter(EditorWindow window) {
        FxTestUtil.runAndWait(() -> window.getEditorControl().fireEvent(
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER,
                        false, false, false, false)));
    }

    private void flush() {
        for (EditorWindow window : windows) {
            try { FxTestUtil.callAndWait(window::pendingFileOperation).get(30, java.util.concurrent.TimeUnit.SECONDS); }
            catch (java.util.concurrent.ExecutionException expectedUiError) { /* assertions inspect lastError */ }
            catch (Exception failure) { throw new AssertionError(failure); }
        }
        FxTestUtil.flushFxEvents();
    }

    @Test
    void closeVetoAlsoProtectsNewOpenAndReadOnlyReplacement() throws IOException {
        File original = tempDir.resolve("veto-original.md").toFile();
        File next = tempDir.resolve("veto-next.md").toFile();
        Files.writeString(original.toPath(), "original"); Files.writeString(next.toPath(), "replacement");
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.openFile(original)); flush();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        java.util.function.Function<MarkdownEditor.ActionRequest, java.util.concurrent.CompletionStage<String>> veto = request -> {
            if (request.kind() == MarkdownEditor.BeforeAction.WILL_CLOSE) {
                calls.incrementAndGet(); return java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("Review first"));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(request.text());
        };
        FxTestUtil.runAndWait(() -> {
            window.getEditor().addActionHook(veto);
            window.newDocument(); window.openFile(next); window.openFileReadOnly(next);
        });
        flush(); assertEquals(3, calls.get()); assertEquals(original, window.getCurrentFile());
        assertEquals("original", FxTestUtil.callAndWait(window.getEditor()::getMarkdown)); assertFalse(window.isReadOnly());
        FxTestUtil.runAndWait(() -> { window.getEditor().removeActionHook(veto); window.newDocument(); });
        flush(); assertEquals("", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
    }

    // ---------- Menüstruktur ----------

    @Test
    void fileMenuExistsWithExpectedItems() {
        EditorWindow window = newWindow();
        var menuBar = FxTestUtil.callAndWait(() -> {
            var root = (javafx.scene.layout.BorderPane) window.getScene().getRoot();
            var top = (VBox) root.getTop();
            return (MenuBar) top.getChildren().get(0);
        });
        assertEquals("Datei", menuBar.getMenus().get(0).getText());

        var labels = menuBar.getMenus().get(0).getItems().stream()
                .filter(item -> !(item instanceof javafx.scene.control.SeparatorMenuItem))
                .map(item -> item.getText())
                .toList();
        assertTrue(labels.contains("Neu"));
        assertTrue(labels.contains("Öffnen..."));
        assertTrue(labels.contains("Speichern"));
        assertTrue(labels.contains("Speichern unter..."));
        assertTrue(labels.contains("Beenden"));
    }

    // ---------- Öffnen ----------

    @Test
    void openFile_loadsContentAndSetsCurrentFile() throws IOException {
        File file = tempDir.resolve("open.md").toFile();
        Files.writeString(file.toPath(), "# Title\n\ntext", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertEquals("# Title\n\ntext", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
        assertEquals(file, window.getCurrentFile());
    }

    @Test
    void openFile_preservesSingleLineBreaksInEditor() throws IOException {
        File file = tempDir.resolve("lines.md").toFile();
        Files.writeString(file.toPath(), "asdf\nasdf\nasdf\nasdf",
                java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertEquals("asdf\nasdf\nasdf\nasdf",
                FxTestUtil.callAndWait(() -> window.getEditorControl().getDocument().getText()));
        assertEquals("asdf\nasdf\nasdf\nasdf",
                FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
    }

    @Test
    void openFile_clearsModifiedFlag() throws IOException {
        File file = tempDir.resolve("clean.md").toFile();
        Files.writeString(file.toPath(), "content", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        type(window, "dirty");
        flush();
        assertTrue(FxTestUtil.callAndWait(window.getEditor()::isModified));

        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertFalse(FxTestUtil.callAndWait(window.getEditor()::isModified));
    }

    @Test
    void openFile_updatesTitle() throws IOException {
        File file = tempDir.resolve("titled.md").toFile();
        Files.writeString(file.toPath(), "x", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertTrue(FxTestUtil.callAndWait(window::getTitle).contains("titled.md"));
    }

    // ---------- Speichern ----------

    @Test
    void saveToFile_writesMarkdown() throws IOException {
        File file = tempDir.resolve("save.md").toFile();

        EditorWindow window = newWindow();
        type(window, "hello");
        flush();
        FxTestUtil.runAndWait(() -> window.saveToFile(file));
        flush();

        assertEquals("hello", Files.readString(file.toPath(), java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(file, window.getCurrentFile());
    }

    @Test
    void saveToFile_preservesSingleLineBreaksBetweenTypedParagraphs() throws IOException {
        File file = tempDir.resolve("lines.md").toFile();

        EditorWindow window = newWindow();
        type(window, "asdf");
        pressEnter(window);
        type(window, "asdf");
        pressEnter(window);
        type(window, "asdf");
        pressEnter(window);
        type(window, "asdf");
        flush();

        FxTestUtil.runAndWait(() -> window.saveToFile(file));
        flush();

        assertEquals("asdf\nasdf\nasdf\nasdf",
                Files.readString(file.toPath(), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void saveToFile_clearsModifiedFlag() throws IOException {
        File file = tempDir.resolve("saved.md").toFile();

        EditorWindow window = newWindow();
        type(window, "hello");
        flush();
        assertTrue(FxTestUtil.callAndWait(window.getEditor()::isModified));

        FxTestUtil.runAndWait(() -> window.saveToFile(file));
        flush();

        assertFalse(FxTestUtil.callAndWait(window.getEditor()::isModified));
    }

    @Test
    void save_usesCurrentFile() throws IOException {
        File file = tempDir.resolve("current.md").toFile();
        Files.writeString(file.toPath(), "original", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();
        FxTestUtil.runAndWait(() -> window.getEditor().goToPosition("original".length()));
        type(window, " changed");
        flush();
        FxTestUtil.runAndWait(window::save);
        flush();

        assertEquals("original changed",
                Files.readString(file.toPath(), java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void save_roundTripsFormattedContent() throws IOException {
        File file = tempDir.resolve("formatted.md").toFile();

        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("# Title\n\n- a\n- b"));
        flush();
        FxTestUtil.runAndWait(() -> window.saveToFile(file));
        flush();

        String content = Files.readString(file.toPath(), java.nio.charset.StandardCharsets.UTF_8);
        assertEquals("# Title\n\n- a\n- b", content);
    }

    // ---------- Dirty-Check ----------

    @Test
    void newDocument_clearsContentWhenConfirmed() {
        EditorWindow window = newWindow();
        window.setConfirmationHandler((title, message) -> true);
        type(window, "content");
        flush();

        FxTestUtil.runAndWait(window::newDocument);
        flush();

        assertEquals("", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
        assertNull(window.getCurrentFile());
    }

    @Test
    void newDocument_keepsContentWhenNotConfirmed() {
        EditorWindow window = newWindow();
        window.setConfirmationHandler((title, message) -> false);
        type(window, "content");
        flush();

        FxTestUtil.runAndWait(window::newDocument);
        flush();

        assertEquals("content", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
    }

    @Test
    void newDocument_doesNotAskWhenNotModified() {
        EditorWindow window = newWindow();
        boolean[] asked = {false};
        window.setConfirmationHandler((title, message) -> {
            asked[0] = true;
            return true;
        });

        FxTestUtil.runAndWait(window::newDocument);
        flush();

        assertFalse(asked[0], "no confirmation expected for unmodified document");
    }

    @Test
    void openFile_keepsContentWhenNotConfirmed() throws IOException {
        File file = tempDir.resolve("keep.md").toFile();
        Files.writeString(file.toPath(), "from file", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        window.setConfirmationHandler((title, message) -> false);
        type(window, "unsaved");
        flush();

        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertEquals("unsaved", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
    }

    @Test
    void openFile_loadsWhenConfirmed() throws IOException {
        File file = tempDir.resolve("load.md").toFile();
        Files.writeString(file.toPath(), "from file", java.nio.charset.StandardCharsets.UTF_8);

        EditorWindow window = newWindow();
        window.setConfirmationHandler((title, message) -> true);
        type(window, "unsaved");
        flush();

        FxTestUtil.runAndWait(() -> window.openFile(file));
        flush();

        assertEquals("from file", FxTestUtil.callAndWait(window.getEditor()::getMarkdown));
    }

    // ---------- Fehlerbehandlung ----------

    @Test
    void dialogChoicesRespectDirtyVetoCancellationAndReadOnlyMode() throws IOException {
        FileWindow window = newWindow();
        File source = tempDir.resolve("source.md").toFile();
        Files.writeString(source.toPath(), "Quelle");
        type(window, "Entwurf");
        flush();
        window.setConfirmationHandler((title, message) -> false);
        FxTestUtil.runAndWait(() -> {
            window.showOpenDialog();
            window.showOpenDialogReadOnly();
            window.save();
            assertEquals(0, window.openRequests);
            assertTrue(window.getEditor().isModified());
            assertNull(window.getCurrentFile());
            window.setConfirmationHandler((title, message) -> true);
            window.showOpenDialogReadOnly();
            window.showOpenDialog();
            assertFalse(window.isReadOnly());
            assertEquals("Entwurf", window.getEditor().getMarkdown());
            window.open = source;
            window.showOpenDialogReadOnly();
        });
        flush();
        FxTestUtil.runAndWait(() -> {
            assertTrue(window.isReadOnly());
            assertFalse(window.getEditorControl().isEditable());
            assertEquals("Quelle", window.getEditor().getMarkdown());
            window.showOpenDialog();
        });
        flush();
        FxTestUtil.runAndWait(() -> {
            assertTrue(window.getEditorControl().isEditable());
            window.save = tempDir.resolve("copy.md").toFile();
            window.showSaveDialog();
        });
        flush();
        assertEquals(window.save, window.getCurrentFile());
        assertEquals("Quelle", Files.readString(window.save.toPath()));
    }

    @Test
    void workspaceFileChoicesUseTabsAndRetainTheOriginalDraft() throws Exception {
        var host = FxTestUtil.callAndWait(() -> new WorkspaceWindow(
                new de.richmarkdown.io.WorkspaceSession(tempDir.resolve("workspace.properties"))));
        File source = tempDir.resolve("first.md").toFile();
        File second = tempDir.resolve("second.md").toFile();
        Files.writeString(source.toPath(), "Erste Datei");
        Files.writeString(second.toPath(), "Zweite Datei");
        try {
            var window = newWindow();
            FxTestUtil.runAndWait(() -> {
                host.show();
                window.attachWorkspace(host);
                window.newDocument();
                host.activeDocument().getEditor().replaceDocument(new com.gluonhq.richtextarea.model.Document("Entwurf"));
                window.showOpenDialog();
                window.showOpenDialogReadOnly();
                assertEquals(1, host.documentCount());
                window.open = source;
                window.showOpenDialogReadOnly();
                assertTrue(host.activeDocument().isReadOnly());
                window.open = second;
                window.showOpenDialog();
                assertFalse(host.activeDocument().isReadOnly());
                assertEquals(3, host.documentCount());
            });
            FxTestUtil.callAndWait(host::pendingFileOperations).get(30, java.util.concurrent.TimeUnit.SECONDS);
            FxTestUtil.runAndWait(() -> {
                assertEquals("Zweite Datei", host.activeDocument().getEditor().getMarkdown());
                window.openFileReadOnly(source);
                assertTrue(host.activeDocument().isReadOnly());
                assertEquals("Erste Datei", host.activeDocument().getEditor().getMarkdown());
                host.selectRelative(-1);
                assertEquals("Entwurf", host.activeDocument().getEditor().getDocumentSnapshot().getText());
                assertEquals(3, host.documentCount());
            });
        } finally {
            FxTestUtil.runAndWait(host::dispose);
        }
    }

    @Test
    void comparisonUsesCurrentDocumentAndPreservesItOnFailureOrCancel() throws IOException {
        FileWindow window = newWindow();
        var errors = new java.util.ArrayList<String>();
        FxTestUtil.runAndWait(() -> {
            window.setErrorHandler(errors::add);
            window.showDiffDialog();
            assertEquals(java.util.List.of(I18n.text("dialog.diff.noFile")), errors);
            assertEquals(0, window.openRequests);
            window.save = tempDir.resolve("current.md").toFile();
            window.save();
        });
        flush();
        type(window, "Entwurf");
        flush();
        File other = tempDir.resolve("other.md").toFile();
        Files.writeString(other.toPath(), "Vergleich");
        FxTestUtil.runAndWait(() -> {
            window.showDiffDialog();
            assertEquals(1, errors.size());
            window.chooserFailure = new IllegalStateException("Fehler bei der Auswahl");
            window.showDiffDialog();
            assertTrue(errors.getLast().contains("Fehler bei der Auswahl"));
            window.chooserFailure = null;
            window.open = other;
            Platform.runLater(window::showDiffDialog);
        });
        FxTestUtil.runAndWait(() -> {
            var pane = Window.getWindows().stream().map(stage -> stage.getScene().getRoot())
                    .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
            var close = pane.getButtonTypes().stream().filter(type -> type.getButtonData().isCancelButton())
                    .findFirst().orElseThrow();
            ((Button) pane.lookupButton(close)).fire();
        });
        FxTestUtil.runAndWait(() -> {
            assertEquals("Entwurf", window.getEditor().getMarkdownSource());
            assertTrue(window.getEditor().isModified());
            assertEquals(window.save, window.getCurrentFile());
        });
    }

    @Test
    void fileMenuExitHonoursBothChoicesInTheDiscardDialog() {
        var window = newWindow();
        type(window, "Entwurf");
        flush();
        FxTestUtil.runAndWait(() -> {
            assertTrue(window.getEditor().isModified());
            window.setConfirmationHandler(null);
        });
        for (var choice : java.util.List.of(de.richmarkdown.ui.dialogs.DialogButtons.KEEP,
                de.richmarkdown.ui.dialogs.DialogButtons.DISCARD)) {
            FxTestUtil.runAndWait(() -> Platform.runLater(window::exit));
            FxTestUtil.runAndWait(() -> {
                var pane = activeDialog();
                assertEquals(I18n.text("confirm.discard"), pane.getContentText());
                ((Button) pane.lookupButton(choice)).fire();
            });
            FxTestUtil.flushFxEvents();
            assertEquals(choice == de.richmarkdown.ui.dialogs.DialogButtons.KEEP,
                    FxTestUtil.callAndWait(window::isShowing));
        }
    }

    private static DialogPane activeDialog() {
        return Window.getWindows().stream().filter(Window::isShowing).map(stage -> stage.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast).findFirst().orElseThrow();
    }

    @Test
    void missingRecentFileIsRemovedWithoutReplacingTheDraft() {
        FxTestUtil.runAndWait(() -> I18n.setSettingsStore(new ApplicationSettings(tempDir)));
        try {
            checkMissingRecentFile();
        } finally {
            FxTestUtil.runAndWait(() -> I18n.setSettingsStore(ApplicationSettings.inMemory()));
        }
    }

    private void checkMissingRecentFile() {
        var window = newWindow();
        var missing = tempDir.resolve("missing-recent.md").toString();
        type(window, "Entwurf");
        flush();
        FxTestUtil.runAndWait(() -> {
            I18n.addRecentFile(missing);
            var bar = (MenuBar) window.getChrome().getChildren().getFirst();
            var recent = (javafx.scene.control.Menu) bar.getMenus().getFirst().getItems().stream()
                    .filter(item -> "menu.recentFiles".equals(item.getId())).findFirst().orElseThrow();
            var first = recent.getItems().stream().filter(item -> "menu.recentFiles.1".equals(item.getId()))
                    .findFirst().orElseThrow();
            assertTrue(first.getText().contains("missing-recent.md"));
            first.fire();
            assertFalse(I18n.getRecentFiles().contains(missing));
        });
        FxTestUtil.runAndWait(() -> {
            var pane = activeDialog();
            assertTrue(pane.getContentText().contains(missing));
            ((Button) pane.lookupButton(javafx.scene.control.ButtonType.OK)).fire();
            assertEquals("Entwurf", window.getEditor().getDocumentSnapshot().getText());
            assertTrue(window.getEditor().isModified());
        });
    }

    @Test
    void readOnlyOpenAndFailedSaveKeepTheOriginalFileAndUnsavedChanges() throws IOException {
        var window = newWindow();
        var original = tempDir.resolve("source.md");
        Files.writeString(original, "Original");
        FxTestUtil.runAndWait(() -> window.openFileReadOnly(original.toFile()));
        flush();
        FxTestUtil.runAndWait(() -> {
            assertTrue(window.isReadOnly());
            assertFalse(window.getEditorControl().isEditable());
            assertEquals("Original", window.getEditor().getDocumentSnapshot().getText());
            window.setReadOnly(false);
            window.getEditor().goToPosition(8);
        });
        type(window, "!");
        flush();
        var target = original.resolve("cannot-save.md").toFile();
        var errors = new java.util.ArrayList<String>();
        FxTestUtil.runAndWait(() -> {
            window.setErrorHandler(errors::add);
            window.saveToFile(target);
        });
        flush();
        FxTestUtil.runAndWait(() -> {
            assertEquals(original.toFile(), window.getCurrentFile());
            assertTrue(window.getEditor().isModified());
            assertEquals("Original!", window.getEditor().getDocumentSnapshot().getText());
            assertEquals(1, errors.size());
            assertEquals(window.getLastError(), errors.getFirst());
            assertTrue(errors.getFirst().contains(target.getName()));
        });
        assertEquals("Original", Files.readString(original));
    }

    @Test
    void externalChangeComparisonKeepsTheDraftAndDoesNotReloadDiskContents() throws IOException {
        var window = newWindow();
        var path = tempDir.resolve("original.md");
        Files.writeString(path, "Original");
        FxTestUtil.runAndWait(() -> window.openFile(path.toFile()));
        flush();
        type(window, "!");
        flush();
        var draft = FxTestUtil.callAndWait(() -> window.getEditor().getDocumentSnapshot().getText());
        Files.writeString(path, "Changed on disk");
        FxTestUtil.runAndWait(() -> {
            window.showExternalChangeNotice("Changed");
            var notice = (javafx.scene.layout.HBox) ((VBox) window.getEditorRoot().getTop()).getChildren().getLast();
            ((Button) notice.getChildren().get(2)).fire();
            var pane = activeDialog();
            assertEquals(I18n.text("dialog.diff.title"), ((javafx.stage.Stage) pane.getScene().getWindow()).getTitle());
            var close = pane.getButtonTypes().stream().filter(type -> type.getButtonData().isCancelButton())
                    .findFirst().orElseThrow();
            ((Button) pane.lookupButton(close)).fire();
            assertEquals(draft, window.getEditor().getDocumentSnapshot().getText());
            assertTrue(window.getEditor().isModified());
        });
    }

    @Test
    void openNonExistentFile_reportsError() {
        EditorWindow window = newWindow();
        File missing = tempDir.resolve("missing.md").toFile();

        // Darf nicht werfen; Fehler wird über den Error-Handler gemeldet
        FxTestUtil.runAndWait(() -> window.openFile(missing));
        flush();

        assertNotNull(window.getLastError());
        assertTrue(window.getLastError().contains("missing.md"));
    }

    @Test
    void fileHandlerIsAccessible() {
        EditorWindow window = newWindow();
        assertNotNull(window.getFileHandler());
    }

    @Test
    void editorIsAccessible() {
        EditorWindow window = newWindow();
        MarkdownEditor editor = window.getEditor();
        assertNotNull(editor);
        assertNotNull(editor.getControl());
    }
}
