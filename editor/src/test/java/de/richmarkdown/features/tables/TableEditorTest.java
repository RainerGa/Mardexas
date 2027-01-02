package de.richmarkdown.features.tables;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.editor.MarkdownEditor;
import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.viewmodel.RichTextAreaViewModel;
import de.richmarkdown.ui.CommandIdentity;
import javafx.concurrent.Task;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Dialog;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TextInputDialog;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.StackPane;
import javafx.stage.FileChooser;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.io.File;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import static org.junit.jupiter.api.Assertions.*;

class TableEditorTest {
    private Stage stage;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @AfterEach void close() { if (stage != null) FxTestUtil.runAndWait(stage::close); }
    private void flush() { for (int i = 0; i < 4; i++) FxTestUtil.flushFxEvents(); }
    private MarkdownEditor editor(String markdown) {
        MarkdownEditor editor = FxTestUtil.callAndWait(() -> { MarkdownEditor created = new MarkdownEditor(); stage = new Stage(); stage.setScene(new Scene(new StackPane(created.getControl()), 700, 500)); stage.show(); created.setMarkdown(markdown); return created; }); flush(); return editor;
    }
    @Test void decoratedSortUndoRedoIsOneCommand() {
        MarkdownEditor editor = editor("Vorher\n\n| Name | Zahl |\n| --- | --- |\n| **Beta** | 2 |\n| *Alpha* | 1 |\n\nNachher");
        String original = FxTestUtil.callAndWait(editor::getMarkdownSource);
        FxTestUtil.runAndWait(() -> { var source = editor.getDocumentSnapshot(); var table = TableDocuments.at(source, source.getText().indexOf("Name")).orElseThrow(); editor.replaceDocument(TableDocuments.replace(source, table, java.util.List.of(table.data().sort(0, false, false)))); }); flush();
        String sorted = FxTestUtil.callAndWait(editor::getMarkdownSource); assertNotEquals(original, sorted); assertTrue(sorted.contains("**Beta**"));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent())); flush(); assertEquals(original, FxTestUtil.callAndWait(editor::getMarkdownSource));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent())); flush(); assertEquals(sorted, FxTestUtil.callAndWait(editor::getMarkdownSource));
    }
    @Test void clipboardTableInsertionUndoAndReadonlyGuard() {
        MarkdownEditor editor = editor("Text"); String original = FxTestUtil.callAndWait(editor::getMarkdownSource);
        FxTestUtil.runAndWait(() -> TableTools.insert(editor, DelimitedTables.parse("A\tB\n1\t2", '\t'))); flush(); assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("| A | B |"));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent())); flush(); assertEquals(original, FxTestUtil.callAndWait(editor::getMarkdownSource));
        FxTestUtil.runAndWait(() -> { editor.getControl().setEditable(false); assertThrows(IllegalStateException.class, () -> TableTools.insert(editor, TableData.plain(java.util.List.of(java.util.List.of("A"))))); });
    }
    @Test void menuContainsAllUserOperations() { MarkdownEditor editor = editor(""); FxTestUtil.runAndWait(() -> assertEquals(16, TableTools.createMenu(editor, () -> stage).getItems().stream().filter(item -> !(item instanceof javafx.scene.control.SeparatorMenuItem)).count())); }
    @Test void insertionAfterEmojiUsesExportedDocumentCoordinates() {
        MarkdownEditor editor = editor("😀 Anfang\n\nEnde");
        FxTestUtil.runAndWait(() -> {
            var model = ((com.gluonhq.richtextarea.RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            int exported = editor.getDocumentSnapshot().getText().indexOf("Ende");
            model.setCaretPosition(model.getTextBuffer().getInternalPosition(exported));
            TableTools.insert(editor, TableData.plain(java.util.List.of(java.util.List.of("Header"), java.util.List.of("Value"))));
        }); flush();
        String markdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        assertTrue(markdown.indexOf("Anfang") < markdown.indexOf("Header"), markdown);
        assertTrue(markdown.indexOf("Header") < markdown.indexOf("Ende"), markdown);
        assertTrue(markdown.contains("😀 Anfang"), markdown);
    }
    @Test void completelyEmptySingleCellTableRetainsItsStructureAndUndo() {
        MarkdownEditor editor = editor("");
        String original = FxTestUtil.callAndWait(editor::getMarkdownSource);
        FxTestUtil.runAndWait(() -> TableTools.insert(editor, DelimitedTables.parse("\"\"", ',')));
        flush();
        assertTrue(FxTestUtil.callAndWait(() -> editor.getStatistics().tables()) > 0,
                "An empty table cell still has a table paragraph decoration");
        assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("|"));
        String tableMarkdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        flush();
        assertEquals(original, FxTestUtil.callAndWait(editor::getMarkdownSource));
        assertEquals(0L, FxTestUtil.callAndWait(() -> editor.getStatistics().tables()));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()));
        flush();
        assertEquals(tableMarkdown, FxTestUtil.callAndWait(editor::getMarkdownSource));
        assertEquals(1L, FxTestUtil.callAndWait(() -> editor.getStatistics().tables()));
    }
}

/** Actual menu handlers with controlled dialog answers and worker completion. */
class TableCommandTest {
    private static final String TABLE = "| Name | Zahl |\n| --- | ---: |\n| B | 10 |\n| A | 2 |";
    private static final String BEFORE = "**😀 Vorher**\n\n";
    private static final String AFTER = "\n\n*Nachher*";
    private final Script interaction = new Script();
    private MarkdownEditor editor;
    private Stage stage;
    private Menu menu;

    @BeforeAll static void toolkit() throws Exception {
        FxTestUtil.startToolkit();
    }

    @AfterEach void close() {
        if (stage != null) FxTestUtil.runAndWait(stage::close);
    }

    private void open(String markdown, String caret) {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            stage = new Stage();
            stage.setScene(new Scene(new StackPane(editor.getControl()), 700, 400));
            stage.show();
            editor.setMarkdown(markdown);
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            int position = editor.getDocumentSnapshot().getText().indexOf(caret);
            assertTrue(position >= 0, caret);
            editor.goToPosition(model().getTextBuffer().getInternalPosition(position));
            menu = TableTools.createMenu(editor, () -> stage, interaction);
        });
        FxTestUtil.flushFxEvents();
    }

    private RichTextAreaViewModel model() {
        return ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
    }

    private MenuItem item(String id) {
        return menu.getItems().stream().filter(entry -> ("table." + id).equals(entry.getId()))
                .findFirst().orElseThrow();
    }

    private void fire(String id, Object... answers) {
        FxTestUtil.runAndWait(() -> {
            ((Runnable) menu.getProperties().get(CommandIdentity.REFRESH)).run();
            assertFalse(item(id).isDisable(), id);
            interaction.answers.addAll(List.of(answers));
            item(id).fire();
            assertTrue(interaction.answers.isEmpty(), id);
        });
        FxTestUtil.flushFxEvents();
    }

    private record State(String markdown, String text, Selection selection, int caret, int undo, int redo) {}

    private State state() {
        return FxTestUtil.callAndWait(() -> new State(editor.getMarkdownSource(),
                editor.getDocumentSnapshot().getText(), model().getSelection(),
                editor.getControl().getCaretPosition(), model().getUndoStackSize(), model().getRedoStackSize()));
    }

    private void assertRows(String... expected) {
        var document = FxTestUtil.callAndWait(editor::getDocumentSnapshot);
        var table = TableDocuments.at(document, document.getText().indexOf("Name")).orElseThrow().data();
        assertEquals(List.of(expected), table.rows().stream().map(row -> row.stream()
                .map(TableData.Cell::text).collect(Collectors.joining("\t"))).toList());
    }

    private void assertOneEdit(State before) {
        var changed = state();
        assertEquals(before.undo() + 1, changed.undo());
        assertTrue(changed.markdown().startsWith(BEFORE), changed.markdown());
        assertTrue(changed.markdown().endsWith(AFTER), changed.markdown());
        FxTestUtil.runAndWait(() -> assertTrue(model().undoImmediately()));
        assertEquals(before.markdown(), state().markdown());
        assertEquals(before.selection(), state().selection());
        assertEquals(before.caret(), state().caret());
        FxTestUtil.runAndWait(() -> assertTrue(model().redoImmediately()));
        assertEquals(changed, state());
    }

    private void select(String start, String end) {
        FxTestUtil.runAndWait(() -> {
            var buffer = model().getTextBuffer();
            String text = buffer.getText();
            int first = buffer.getInternalPosition(text.indexOf(start));
            int last = buffer.getInternalPosition(text.indexOf(end) + end.length());
            model().setSelection(new Selection(first, last));
        });
    }

    private void clipboard(String text) {
        FxTestUtil.runAndWait(() -> {
            var content = new ClipboardContent();
            content.putString(text);
            assertTrue(Clipboard.getSystemClipboard().setContent(content));
        });
    }

    private String clipboard() {
        return FxTestUtil.callAndWait(() -> Clipboard.getSystemClipboard().getString());
    }

    @Test void clipboardInsertionAndRectangularCopyPasteKeepAlignment() {
        open(BEFORE + "Ende" + AFTER, "Ende");
        clipboard("Name\tZahl\nB\t10\nA\t2");
        State original = state();
        fire("pasteTsv");
        assertRows("Name\tZahl", "B\t10", "A\t2");
        assertOneEdit(original);
        State before = state();
        fire("copyRegion", "2", "1", "3", "2");
        assertEquals("B\t10\nA\t2\n", clipboard());
        assertEquals(before, state());
        clipboard("X\t3\nY\t4");
        fire("pasteRegion", "2", "1");
        assertRows("Name\tZahl", "X\t3", "Y\t4");
        assertOneEdit(before);
    }

    @Test void readOnlyCopyAndPasteErrorsDoNotChangeTheDocumentOrClipboard() {
        open(BEFORE + TABLE + AFTER, "Name");
        select("Name", "Name");
        clipboard("X\t3\nY\t4");
        State before = state();
        fire("pasteRegion", "3", "2");
        assertEquals(before, state());
        assertEquals("X\t3\nY\t4", clipboard());
        assertEquals(1, interaction.errors.size());
        fire("copyRegion", "1", "1", "2", Script.CANCEL);
        assertEquals("X\t3\nY\t4", clipboard());
        assertEquals(before, state());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        fire("copyRegion", "1", "2", "3", "2");
        assertEquals("Zahl\n10\n2\n", clipboard());
        assertEquals(before, state());
        FxTestUtil.runAndWait(() -> {
            assertTrue(item("pasteRegion").isDisable());
            assertTrue(item("joinNext").isDisable());
            assertTrue(item("calculateColumn").isDisable());
        });
    }

    @ParameterizedTest
    @CsvSource({"duplicateRow,2,2", "duplicateColumn,2,2", "moveRow,2,3", "moveColumn,1,2"})
    void rowAndColumnCommandsUseOneBasedIndicesAndOneUndoableEdit(String id, String first, String second) {
        open(BEFORE + TABLE + AFTER, "Name");
        State before = state();
        if (id.startsWith("duplicate")) fire(id, first);
        else fire(id, first, second);
        switch (id) {
            case "duplicateRow" -> assertRows("Name\tZahl", "B\t10", "B\t10", "A\t2");
            case "duplicateColumn" -> assertRows("Name\tZahl\tZahl", "B\t10\t10", "A\t2\t2");
            case "moveRow" -> assertRows("Name\tZahl", "A\t2", "B\t10");
            case "moveColumn" -> {
                assertTrue(state().markdown().contains("| Zahl | Name |\n| ---: | --- |\n| 10 | B |\n| 2 | A |"));
                assertTrue(state().text().contains("Zahl\u200bName\u200b10\u200bB\u200b2\u200bA"));
            }
            default -> fail(id);
        }
        assertOneEdit(before);
    }

    @Test void sortingUsesColumnPriorityNumericOrderAndPreservesSelectionAfterEmoji() {
        open(BEFORE + TABLE.replace("| A | 2 |", "| B | 2 |\n| A | 1 |") + AFTER, "Name");
        select("Name", "Name");
        State before = state();
        fire("sortColumns", "1, 2", "Text aufsteigend");
        assertRows("Name\tZahl", "A\t1", "B\t10", "B\t2");
        assertEquals(before.selection(), state().selection());
        assertOneEdit(before);
        fire("sortColumns", "2", "Zahlen absteigend");
        assertRows("Name\tZahl", "B\t10", "B\t2", "A\t1");
        State sorted = state();
        fire("sortColumns", "2", "Zahlen absteigend");
        assertEquals(sorted, state());
    }

    @Test void invalidInputsAndDismissedDialogsPreserveSelectionAndBothHistoryStacks() {
        open(BEFORE + TABLE + AFTER, "Name");
        fire("duplicateRow", "1");
        FxTestUtil.runAndWait(() -> assertTrue(model().undoImmediately()));
        select("Name", "Name");
        State before = state();
        assertTrue(before.redo() > 0);
        fire("moveRow", "2", Script.CANCEL);
        fire("sortColumns", "1", Script.CANCEL);
        fire("calculateColumn", "2", "Summe", ButtonType.CANCEL);
        assertEquals(before, state());
        assertTrue(interaction.errors.isEmpty());
        fire("duplicateColumn", "0");
        fire("moveRow", "x");
        fire("sortColumns", "1,");
        fire("sortColumns", "1,2,3", "Text aufsteigend");
        fire("split", "1");
        fire("calculateColumn", "1", "Summe");
        fire("joinNext");
        assertEquals(7, interaction.errors.size());
        assertEquals(before, state());
        assertTrue(FxTestUtil.callAndWait(() -> model().redoImmediately()));
        assertRows("Name\tZahl", "Name\tZahl", "B\t10", "A\t2");
    }

    @ParameterizedTest
    @CsvSource({"Summe,12", "Mittelwert,6", "Minimum,2", "Maximum,10"})
    void calculationRequiresConfirmationBeforeReplacingTheTargetCell(String mode, String result) {
        open(BEFORE + TABLE + AFTER, "Name");
        State before = state();
        fire("calculateColumn", "2", mode, ButtonType.OK, "3", "2");
        assertTrue(interaction.confirmation.startsWith("Ergebnis: " + result + "\n"));
        assertRows("Name\tZahl", "B\t10", "A\t" + result);
        assertTrue(state().markdown().contains("| --- | ---: |"));
        assertOneEdit(before);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Zweite Kopfzeile weglassen", "Zweite Kopfzeile als Daten behalten"})
    void splitAndJoinKeepTheHeaderAccordingToTheSelectedMode(String mode) {
        open(BEFORE + TABLE + AFTER, "Name");
        State before = state();
        fire("split", "3");
        assertRows("Name\tZahl", "B\t10");
        assertEquals(2, state().markdown().lines().filter("| Name | Zahl |"::equals).count());
        assertOneEdit(before);
        State split = state();
        fire("joinNext", mode);
        if (mode.endsWith("weglassen")) assertRows("Name\tZahl", "B\t10", "A\t2");
        else assertRows("Name\tZahl", "B\t10", "Name\tZahl", "A\t2");
        assertOneEdit(split);
        fire("joinNext");
        assertEquals(1, interaction.errors.size());
    }

    @Test void joinRejectsMissingAndIncompatibleTables() {
        open(TABLE, "Name");
        State before = state();
        fire("joinNext");
        assertEquals(before, state());
        assertTrue(interaction.errors.getFirst().contains("folgende Tabelle"));
        FxTestUtil.runAndWait(() -> editor.setMarkdown(TABLE + "\n\n| X |\n| --- |\n| 3 |"));
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> editor.goToPosition(0));
        before = state();
        fire("joinNext", "Zweite Kopfzeile weglassen");
        assertEquals(before, state());
        assertTrue(interaction.errors.getLast().contains("Spalten"));
    }

    @Test void shrinkingATableClampsSelectionAndCaretWithoutDeletingAdjacentText() {
        open(BEFORE + TABLE.replace("| A | 2 |", "| A | 12345 |") + AFTER, "12345");
        select("12345", "12345");
        clipboard("3");
        State before = state();
        fire("pasteRegion", "3", "2");
        assertRows("Name\tZahl", "B\t10", "A\t3");
        assertEquals("3", FxTestUtil.callAndWait(() -> model().getTextBuffer().getText(
                model().getSelection().getStart(), model().getSelection().getEnd())));
        assertOneEdit(before);
    }

    @Test void singleRowDisablesSplitAndCalculationAndCrossParagraphSelectionIsNotReused() {
        open(BEFORE + "| Name | Zahl |\n| --- | --- |" + AFTER, "Name");
        FxTestUtil.runAndWait(() -> {
            assertTrue(item("split").isDisable());
            assertTrue(item("calculateColumn").isDisable());
        });
        select("Vorher", "Name");
        fire("transpose");
        assertRows("Name", "Zahl");
        assertEquals(Selection.UNDEFINED, state().selection());
        select("Name", "Nachher");
        fire("transpose");
        assertRows("Name\tZahl");
        assertEquals(Selection.UNDEFINED, state().selection());
    }

    @Test void importAndExportUseRealUtf8FilesAndKeepTheCapturedInsertionPosition(@TempDir Path directory)
            throws Exception {
        open(BEFORE + "Ende" + AFTER, "Ende");
        State before = state();
        interaction.file = directory.resolve("input.csv").toFile();
        Files.writeString(interaction.file.toPath(), "\ufeffName;Zahl\r\n\"A;B\";2\r\n😀");
        fire("importDelimited", "Semikolon");
        FxTestUtil.runAndWait(() -> editor.goToPosition(0));
        interaction.complete();
        assertRows("Name\tZahl", "A;B\t2", "😀\t");
        assertTrue(state().text().indexOf("😀\u200b") < state().text().indexOf("Ende"));
        assertEquals(before.undo() + 1, state().undo());
        FxTestUtil.runAndWait(() -> {
            editor.goToPosition(model().getTextBuffer().getInternalPosition(
                    editor.getDocumentSnapshot().getText().indexOf("Name")));
            editor.getControl().setEditable(false);
        });
        State imported = state();
        for (String extension : List.of("TSV", "csv")) {
            interaction.file = directory.resolve("result." + extension).toFile();
            if (extension.equals("TSV")) fire("exportDelimited");
            else fire("exportDelimited", "Komma");
            interaction.complete();
            String separator = extension.equals("TSV") ? "\t" : ",";
            assertEquals("Name" + separator + "Zahl\nA;B" + separator + "2\n😀" + separator + "\n",
                    Files.readString(interaction.file.toPath()));
        }
        assertEquals(imported, state());
        assertEquals(List.of(false, true, true), interaction.saveRequests);
    }

    @Test void cancellationAndFileFailuresNeverCreateAnUndoEntryOrPartialFile(@TempDir Path directory)
            throws Exception {
        open("Text", "Text");
        State before = state();
        fire("importDelimited");
        interaction.file = directory.resolve("missing.csv").toFile();
        fire("importDelimited", Script.CANCEL);
        assertNull(interaction.pending);
        fire("importDelimited", "Tabulator");
        interaction.complete();
        interaction.file = directory.resolve("bad.tsv").toFile();
        Files.writeString(interaction.file.toPath(), "\"unclosed");
        fire("importDelimited");
        interaction.complete();
        Files.writeString(interaction.file.toPath(), "A\t\"B\nC\"");
        fire("importDelimited");
        interaction.complete();
        try (var file = new RandomAccessFile(interaction.file, "rw")) {
            file.setLength(DelimitedTables.MAX_CHARACTERS * 4L + 1);
        }
        fire("importDelimited");
        interaction.complete();
        assertEquals(4, interaction.errors.size());
        assertTrue(interaction.errors.getLast().contains("zu groß"));
        assertEquals(before, state());
    }

    @Test void exportCancellationAndWriteFailurePreserveTheSourceAndExistingDestination(@TempDir Path directory)
            throws Exception {
        open(TABLE, "Name");
        State before = state();
        fire("exportDelimited");
        interaction.file = directory.resolve("existing.tsv").toFile();
        Files.createDirectory(interaction.file.toPath());
        Path marker = interaction.file.toPath().resolve("keep.txt");
        Files.writeString(marker, "keep");
        fire("exportDelimited");
        interaction.complete();
        assertEquals(1, interaction.errors.size());
        assertEquals("keep", Files.readString(marker));
        assertEquals(before, state());
    }

    @ParameterizedTest
    @ValueSource(strings = {"text", "style", "readOnly"})
    void pendingImportRejectsChangesToTextStylesOrEditability(String change, @TempDir Path directory)
            throws Exception {
        open("Text", "Text");
        interaction.file = directory.resolve("input.tsv").toFile();
        Files.writeString(interaction.file.toPath(), "A\tB\n1\t2");
        fire("importDelimited");
        FxTestUtil.runAndWait(() -> {
            if (change.equals("readOnly")) editor.getControl().setEditable(false);
            else editor.setMarkdown(change.equals("text") ? "Neu" : "**Text**");
        });
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        State changed = state();
        interaction.complete();
        assertEquals(changed, state());
        assertEquals(1, interaction.errors.size());
        assertTrue(interaction.errors.getFirst().contains(change.equals("readOnly") ? "schreibgeschützt" : "geändert"));
    }

    private static final class Script extends TableTools.Interaction {
        private static final Object CANCEL = new Object();
        private final LinkedList<Object> answers = new LinkedList<>();
        private final List<String> errors = new ArrayList<>();
        private final List<Boolean> saveRequests = new ArrayList<>();
        private String confirmation;
        private File file;
        private Task<?> pending;

        @Override @SuppressWarnings("unchecked")
        <T> Optional<T> show(Dialog<T> dialog) {
            if (dialog instanceof Alert alert && alert.getAlertType() == Alert.AlertType.ERROR) {
                errors.add(alert.getContentText());
                return Optional.empty();
            }
            Object answer = answers.removeFirst();
            if (answer == CANCEL) return Optional.empty();
            if (dialog instanceof Alert alert) {
                confirmation = alert.getContentText();
                assertTrue(alert.getButtonTypes().contains(answer));
            } else if (dialog instanceof ChoiceDialog<?> choice) {
                assertTrue(choice.getItems().contains(answer), choice.getTitle());
            } else {
                assertInstanceOf(TextInputDialog.class, dialog);
                assertInstanceOf(String.class, answer);
            }
            return Optional.of((T) answer);
        }

        @Override File choose(FileChooser chooser, Window owner, boolean save) {
            assertEquals(2, chooser.getExtensionFilters().size());
            saveRequests.add(save);
            return file;
        }

        @Override void start(Task<?> task) {
            assertNull(pending);
            pending = task;
        }

        void complete() {
            assertNotNull(pending);
            pending.run();
            pending = null;
            FxTestUtil.flushFxEvents();
            FxTestUtil.flushFxEvents();
        }
    }
}
