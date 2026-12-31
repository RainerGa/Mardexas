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

package de.richmarkdown.io;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.event.ActionEvent;
import javafx.scene.Scene;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.nio.file.Files;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests f�r den AutoSave-Dienst (AddFeatures #15).
 * Pr�ft Wiederherstellungsdatei, Speichern bei Modifikation und Wiederherstellung.
 */
class AutoSaveServiceTest {

    private MarkdownEditor editor;
    private AutoSaveService autoSave;
    private Path recoveryFile;
    private Stage stage;

    @TempDir
    Path tempDir;

    @BeforeAll
    static void initToolkit() throws Exception {
        FxTestUtil.startToolkit();
    }

    @BeforeEach
    void setUp() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            stage = new Stage();
            stage.setScene(new Scene(new StackPane(editor.getControl()), 800, 600));
            stage.show();
            recoveryFile = tempDir.resolve(".config").resolve("autosave.md");
            autoSave = new AutoSaveService(editor, 100, recoveryFile);
        });
    }

    @AfterEach
    void tearDown() {
        FxTestUtil.runAndWait(() -> { autoSave.close(); stage.close(); });
    }

    private void invokeSaveIfModified() throws Exception {
        Method method = AutoSaveService.class.getDeclaredMethod("saveIfModified");
        method.setAccessible(true);
        FxTestUtil.runAndWait(() -> {
            try {
                method.invoke(autoSave);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        });
        FxTestUtil.callAndWait(autoSave::pendingWrite).get(10, java.util.concurrent.TimeUnit.SECONDS);
        FxTestUtil.flushFxEvents();
    }

    private void setModifiedContent(String text) {
        FxTestUtil.runAndWait(() -> {
            editor.getControl().getActionFactory().insertText(text).execute(new ActionEvent());
        });
        FxTestUtil.flushFxEvents();
    }

    @Test
    void hasRecoveryFileIsFalseInitially() {
        assertFalse(FxTestUtil.callAndWait(autoSave::hasRecoveryFile),
                "keine Wiederherstellungsdatei vor dem ersten Speichern");
    }

    @Test
    void recoverReturnsFalseWhenNoFileExists() {
        assertFalse(FxTestUtil.callAndWait(autoSave::recover),
                "recover() liefert false, wenn keine Datei existiert");
    }

    @Test
    void deleteRecoveryFileDoesNotThrowWhenAbsent() {
        // darf keine Ausnahme werfen, wenn keine Datei vorhanden ist
        assertDoesNotThrow(() -> FxTestUtil.runAndWait(autoSave::deleteRecoveryFile));
    }

    @Test
    void saveIfModifiedCreatesRecoveryFile() throws Exception {
        setModifiedContent("Testinhalt");
        assertTrue(FxTestUtil.callAndWait(editor::isModified), "Editor ist nach Einfügen modifiziert");
        invokeSaveIfModified();
        assertTrue(FxTestUtil.callAndWait(editor::isModified), "Recovery must preserve unsaved changes");

        assertTrue(FxTestUtil.callAndWait(autoSave::hasRecoveryFile),
                "Wiederherstellungsdatei wurde nach Modifikation erstellt");
        assertTrue(FxTestUtil.callAndWait(() -> java.nio.file.Files.exists(recoveryFile)),
                "Datei existiert auf dem Dateisystem");
    }

    @Test
    void recoverRestoresContentAndDeletesFile() throws Exception {
        setModifiedContent("Wiederherstellungstext");
        invokeSaveIfModified();

        assertTrue(FxTestUtil.callAndWait(autoSave::hasRecoveryFile));

        // Neuen Inhalt setzen, dann wiederherstellen
        setModifiedContent("Neuer Inhalt");
        boolean recovered = FxTestUtil.callAndWait(autoSave::recover);
        FxTestUtil.flushFxEvents();

        FxTestUtil.callAndWait(autoSave::pendingWrite).get(10, java.util.concurrent.TimeUnit.SECONDS);
        assertTrue(recovered, "recover() liefert true bei erfolgreicher Wiederherstellung");
        assertEquals("Wiederherstellungstext", FxTestUtil.callAndWait(editor::getMarkdown),
                "Editor-Inhalt wurde aus Wiederherstellungsdatei wiederhergestellt");
        assertFalse(FxTestUtil.callAndWait(autoSave::hasRecoveryFile),
                "Wiederherstellungsdatei wurde nach recover() gelöscht");
    }

    @Test
    void noRecoveryFileWhenNotModified() throws Exception {
        // Editor ist nicht modifiziert, kein Autosave
        invokeSaveIfModified();
        assertFalse(FxTestUtil.callAndWait(autoSave::hasRecoveryFile),
                "keine Wiederherstellungsdatei bei unverändertem Dokument");
    }

    @Test
    void startAndStopDoNotThrow() {
        assertDoesNotThrow(() -> FxTestUtil.runAndWait(autoSave::start));
        assertDoesNotThrow(() -> FxTestUtil.runAndWait(autoSave::stop));
    }

    @Test
    void unreadableRecoveryFileIsRetained() throws Exception {
        Files.createDirectories(recoveryFile.getParent());
        Files.write(recoveryFile, new byte[]{(byte) 0xff});
        assertFalse(FxTestUtil.callAndWait(autoSave::recover));
        assertTrue(autoSave.hasRecoveryFile());
    }

    @Test
    void modifiedBlankOrReadOnlyDocumentDoesNotReplaceRecoveryFile() throws Exception {
        Files.createDirectories(recoveryFile.getParent());
        Files.writeString(recoveryFile, "existing");
        setModifiedContent("   ");
        invokeSaveIfModified();
        assertEquals("existing", Files.readString(recoveryFile));
        setModifiedContent("new");
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        invokeSaveIfModified();
        assertEquals("existing", Files.readString(recoveryFile));
    }
}
