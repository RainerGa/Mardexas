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
