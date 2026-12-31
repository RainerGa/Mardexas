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

package de.richmarkdown.features.tables;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.scene.Scene;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the control's key handlers with tables created by the Markdown parser. */
class TableKeyboardMarkdownTest {
    private MarkdownEditor editor;
    private Stage stage;

    @BeforeAll static void toolkit() throws InterruptedException {
        FxTestUtil.startToolkit();
    }

    @AfterEach void close() {
        if (stage != null) FxTestUtil.runAndWait(stage::close);
    }

    @Test void tabPastLastCellAppendsOneRowAndSurvivesReopening(@TempDir Path directory) throws Exception {
        String source = "😀 Vorher\n\n| **Name** | Zahl |\n| --- | ---: |\n| Alpha | 12 |";
        open(source, "Alpha");
        press(KeyCode.TAB, false);
        assertEquals("12", selectedText());
        press(KeyCode.TAB, true);
        assertEquals("Alpha", selectedText());
        press(KeyCode.TAB, false);
        type("3");
        press(KeyCode.TAB, false);
        type("B");

        String expected = source.replace("12", "3") + "\n| B |  |";
        Path file = directory.resolve("table.md");
        FxTestUtil.callAndWait(() -> editor.saveAsync(file.toFile())).get(FxTestUtil.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(expected, Files.readString(file));
        FxTestUtil.callAndWait(() -> editor.openAsync(file.toFile())).get(FxTestUtil.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(expected, FxTestUtil.callAndWait(editor::getMarkdownSource));
        var reopened = FxTestUtil.callAndWait(editor::getDocumentSnapshot);
        var table = TableDocuments.at(reopened, reopened.getText().indexOf("Name")).orElseThrow().data();
        assertEquals(3, table.rows().size());
        var appended = table.rows().getLast();
        assertEquals("B", appended.getFirst().text());
        assertEquals("", appended.getLast().text());
        assertEquals(javafx.scene.text.TextAlignment.RIGHT, appended.getLast().alignment());
    }

    @Test void deleteAtCellBoundaryLeavesEmptyCellAndFollowingParagraphIntact() {
        String source = "| A | B | C |\n| --- | --- | --- |\n| 1 |  | 3 |\n\nNachher";
        open(source, "1");
        press(KeyCode.TAB, false);
        press(KeyCode.DELETE, false);
        assertEquals(source, FxTestUtil.callAndWait(editor::getMarkdownSource));
        type("2");
        assertEquals(source.replace("| 1 |  |", "| 1 | 2 |"), FxTestUtil.callAndWait(editor::getMarkdownSource));
    }

    @Test void firstCellShiftTabAndSingleColumnFinalTabPreserveTableAndUndoContext() {
        String source = "| Name |\n| ---: |";
        open(source, "Name");
        press(KeyCode.TAB, true);
        assertEquals(source, FxTestUtil.callAndWait(editor::getMarkdownSource));
        assertEquals(0, FxTestUtil.callAndWait(editor::getInternalCaretPosition));
        press(KeyCode.TAB, false);
        assertEquals(source + "\n|  |", FxTestUtil.callAndWait(editor::getMarkdownSource));
        type("X");
        assertEquals(source + "\n| X |", FxTestUtil.callAndWait(editor::getMarkdownSource));
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            assertTrue(model.undoImmediately());
            assertTrue(model.undoImmediately());
        });
        assertEquals(source, FxTestUtil.callAndWait(editor::getMarkdownSource));
    }

    @Test void enterMovesWithinTheSameColumnAndShiftEnterReturnsWithoutAddingRows() {
        String source = "| A | B |\n| --- | --- |\n| 😀 | Wert |\n\nNachher";
        open(source, "B");
        press(KeyCode.ENTER, false);
        assertEquals(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("Wert") + 4),
                FxTestUtil.callAndWait(() -> editor.getControl().getCaretPosition()));
        press(KeyCode.ENTER, true);
        assertEquals(3, FxTestUtil.callAndWait(() -> editor.getControl().getCaretPosition()));
        assertEquals(source, FxTestUtil.callAndWait(editor::getMarkdownSource));
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "{index} {0} → Tabelle → {1}")
    @org.junit.jupiter.params.provider.MethodSource("adjacentLists")
    void keyboardEditingBetweenListsSurvivesUndoAndFileReopening(String before, String after,
                                                               @TempDir Path directory) throws Exception {
        String source = before + "\n\n| **Spalte** | Wert |\n| --- | ---: |\n| 😀 A | 12 |\n\n" + after;
        open(source, "😀 A");
        press(KeyCode.TAB, false);
        assertEquals("12", selectedText());
        type("9");
        String expected = source.replace("| 😀 A | 12 |", "| 😀 A | 9 |");
        assertEquals(expected, FxTestUtil.callAndWait(editor::getMarkdownSource));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        FxTestUtil.flushFxEvents();
        assertEquals(source, FxTestUtil.callAndWait(editor::getMarkdownSource));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()));
        FxTestUtil.flushFxEvents();
        assertEquals(expected, FxTestUtil.callAndWait(editor::getMarkdownSource));
        Path file = directory.resolve("Listen und Tabelle.md");
        FxTestUtil.callAndWait(() -> editor.saveAsync(file.toFile())).get(FxTestUtil.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(expected, Files.readString(file));
        FxTestUtil.callAndWait(() -> editor.openAsync(file.toFile())).get(FxTestUtil.TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(expected, FxTestUtil.callAndWait(editor::getMarkdownSource));
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> adjacentLists() {
        var lists = java.util.List.of("- Eins\n- Zwei", "7. Sieben\n8. Acht", "- Oben\n  - Unten",
                "- [ ] Offen\n- [x] Fertig");
        return lists.stream().flatMap(before -> lists.stream()
                .map(after -> org.junit.jupiter.params.provider.Arguments.of(before, after)));
    }

    private void open(String markdown, String cell) {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            stage = new Stage();
            stage.setScene(new Scene(new StackPane(editor.getControl()), 700, 400));
            stage.show();
            editor.setMarkdown(markdown);
        });
        // Opening queues both the control action and the model update.
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            var buffer = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel().getTextBuffer();
            editor.goToPosition(buffer.getInternalPosition(buffer.getText().indexOf(cell)));
        });
    }

    private String selectedText() {
        return FxTestUtil.callAndWait(() -> {
            var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            var selection = model.getSelection();
            return selection.isDefined() ? model.getTextBuffer().getText(selection.getStart(), selection.getEnd()) : "";
        });
    }

    private void press(KeyCode code, boolean shift) {
        FxTestUtil.runAndWait(() -> editor.getControl().fireEvent(
                new KeyEvent(KeyEvent.KEY_PRESSED, "", "", code, shift, false, false, false)));
    }

    private void type(String character) {
        FxTestUtil.runAndWait(() -> editor.getControl().fireEvent(
                new KeyEvent(KeyEvent.KEY_TYPED, character, "", KeyCode.UNDEFINED, false, false, false, false)));
    }
}
