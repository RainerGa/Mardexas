package de.richmarkdown.features.tables;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.Document;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.ui.CommandIdentity;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.Dialog;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextInputDialog;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.stage.FileChooser;
import javafx.stage.Window;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

/** Optional table menu, using one undoable document command per operation. */
public final class TableTools {
    private final MarkdownEditor editor;
    private final Supplier<Window> owner;
    private final Interaction interaction;

    private TableTools(MarkdownEditor editor, Supplier<Window> owner, Interaction interaction) {
        this.editor = editor;
        this.owner = owner;
        this.interaction = interaction;
    }

    /** The dialog and worker boundaries are local to one menu. */
    static class Interaction {
        <T> Optional<T> show(Dialog<T> dialog) {
            return dialog.showAndWait();
        }

        File choose(FileChooser chooser, Window owner, boolean save) {
            return save ? chooser.showSaveDialog(owner) : chooser.showOpenDialog(owner);
        }

        void start(Task<?> task) {
            Thread thread = new Thread(task, "mardexas-table-io");
            thread.setDaemon(true);
            thread.start();
        }
    }

    public static Menu createMenu(MarkdownEditor editor, Supplier<Window> owner) {
        return createMenu(editor, owner, new Interaction());
    }

    public static void installCalculationButtons(MarkdownEditor editor) {
        var control = editor.getControl();
        var tools = new TableTools(editor, () -> control.getScene().getWindow(), new Interaction());
        new TableCalculationButtons(control, position -> {
            try {
                tools.calculation(false, position);
            } catch (RuntimeException failure) {
                tools.error(failure);
            }
        });
    }

    static Menu createMenu(MarkdownEditor editor, Supplier<Window> owner, Interaction interaction) {
        return new TableTools(editor, owner, interaction).menu();
    }

    private Menu menu() {
        Menu menu = new Menu("Erweiterte Tabellenfunktionen");
        menu.setId("menu.advancedTables");
        menu.getItems().addAll(
                item("table.pasteTsv", "Tabelle aus Zwischenablage (TSV)…",
                        () -> insert(editor, clipboardTable())),
                item("table.importDelimited", "CSV-/TSV-Tabelle importieren…", this::importFile),
                item("table.exportDelimited", "Tabelle als CSV/TSV exportieren…", this::exportFile),
                item("table.copyRegion", "Zellbereich kopieren (TSV)…", this::copyRegion),
                item("table.pasteRegion", "Zellen aus Zwischenablage einsetzen (TSV)…",
                        () -> edit(this::pasteRegion)),
                new SeparatorMenuItem(),
                item("table.sortColumns", "Nach Spalten sortieren…", () -> edit(this::sort)),
                item("table.transpose", "Transponieren", () -> edit(table -> List.of(table.transpose()))),
                item("table.duplicateRow", "Zeile duplizieren…", () -> edit(table -> List.of(
                        table.duplicateRow(index("Zeile duplizieren (1 = Kopfzeile)", table.rows().size()))))),
                item("table.duplicateColumn", "Spalte duplizieren…", () -> edit(table -> List.of(
                        table.duplicateColumn(index("Spalte duplizieren", table.width()))))),
                item("table.moveRow", "Zeile verschieben…", () -> edit(table -> List.of(
                        table.moveRow(index("Ausgangszeile", table.rows().size()), index("Zielzeile", table.rows().size()))))),
                item("table.moveColumn", "Spalte verschieben…", () -> edit(table -> List.of(
                        table.moveColumn(index("Ausgangsspalte", table.width()), index("Zielspalte", table.width()))))),
                item("table.split", "Tabelle teilen…", () -> edit(table ->
                        table.split(index("Vor welcher Zeile teilen? (ab 2)", table.rows().size())))),
                item("table.joinNext", "Mit nächster Tabelle verbinden…", this::join),
                item("table.calculateColumn", "Spalte berechnen…", () -> edit(this::calculate))
        );
        menu.getItems().addAll(new SeparatorMenuItem(),
                item("table.openCalculation", "In Tabellenkalkulation öffnen…", () -> calculation(false, exportedCaret(editor))),
                item("table.newCalculation", "Neue Kalkulation einfügen…", () -> calculation(true, exportedCaret(editor))));
        menu.getProperties().put(CommandIdentity.REFRESH, (Runnable) () -> updateAvailability(menu));
        menu.setOnShowing(event -> updateAvailability(menu));
        updateAvailability(menu);
        return menu;
    }

    private void updateAvailability(Menu menu) {
        boolean editable = editor.getControl().isEditable();
        var paragraph = editor.getControl().getDecorationAtParagraph();
        var table = paragraph != null && paragraph.hasTableDecoration() ? paragraph.getTableDecoration() : null;
        for (int i = 0; i < menu.getItems().size(); i++) {
            MenuItem item = menu.getItems().get(i);
            if (item instanceof SeparatorMenuItem) continue;
            if (i < 2) item.setDisable(!editable || table != null);
            else item.setDisable(table == null || i > 3 && !editable);
        }
        menu.getItems().getLast().setDisable(!editable || table != null);
        menu.getItems().get(menu.getItems().size() - 2).setDisable(table == null);
        if (table != null) {
            menu.getItems().get(12).setDisable(!editable || table.getRows() < 2);
            menu.getItems().get(14).setDisable(!editable || table.getRows() < 2);
        }
    }

    private void calculation(boolean create, int caret) {
        Document before = editor.getDocumentSnapshot();
        var source = create ? null : TableDocuments.at(before, caret)
                .orElseThrow(() -> new IllegalArgumentException("Bitte zuerst in eine Tabelle klicken."));
        var book = CalculationTable.open(source, owner.get());
        if (book == null) return;
        int originalCaret = exportedCaret(editor);
        var spreadsheet = new de.richcalcarea.javafx.SpreadsheetEditor(book);
        spreadsheet.setEditable(editor.getControl().isEditable());
        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle("Tabellenkalkulation");
        dialog.setResizable(true);
        dialog.getDialogPane().setPrefSize(1000, 680);
        dialog.getDialogPane().setContent(spreadsheet);
        ButtonType apply = new ButtonType("Übernehmen", ButtonBar.ButtonData.OK_DONE);
        dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
        if (spreadsheet.grid().isEditable()) dialog.getDialogPane().getButtonTypes().add(apply);
        dialog.getDialogPane().lookupButton(ButtonType.CANCEL).requestFocus();
        if (spreadsheet.grid().isEditable()) {
            dialog.getDialogPane().lookupButton(apply).addEventFilter(javafx.event.ActionEvent.ACTION,
                    event -> spreadsheet.commit());
        }
        if (show(dialog).orElse(null) != apply) return;
        checkUnchanged(before, "Das Dokument wurde geändert. Bitte die Kalkulation erneut öffnen.");
        Document result = CalculationTable.document(book, source);
        if (create) {
            Document insertion = TableDocuments.insertion(before, caret, TableDocuments.at(result, 0).orElseThrow().data());
            result = CalculationTable.decorate(insertion, book);
            editor.replaceRange(caret, caret, result, Selection.UNDEFINED);
        } else {
            int position = CalculationTable.resultCaret(source, result, originalCaret);
            result = new Document(result.getText(), result.getDecorations(), position);
            editor.replaceRange(source.start(), source.end(), result, Selection.UNDEFINED);
        }
        Platform.runLater(editor.getControl()::requestFocus);
    }

    private MenuItem item(String id, String text, Runnable action) {
        MenuItem item = new MenuItem(text);
        item.setId(id);
        item.setOnAction(event -> {
            try {
                action.run();
            } catch (Cancelled ignored) {
                // A dismissed dialog leaves the document and clipboard untouched.
            } catch (RuntimeException failure) {
                error(failure);
            }
        });
        return item;
    }

    private <T> Optional<T> show(Dialog<T> dialog) {
        dialog.initOwner(owner.get());
        return interaction.show(dialog);
    }

    private void error(Throwable failure) {
        Alert alert = new Alert(Alert.AlertType.ERROR);
        alert.setTitle("Tabellenbearbeitung");
        alert.setHeaderText("Die Tabellenaktion konnte nicht ausgeführt werden.");
        alert.setContentText(failure.getMessage());
        show(alert);
    }

    private static int exportedCaret(MarkdownEditor editor) {
        // RichTextAreaSkin already exports its internal caret through the control property.
        // Converting that property a second time shifts positions after an emoji or image.
        return Math.max(0, editor.getControl().getCaretPosition());
    }

    private static void editable(MarkdownEditor editor) {
        if (!editor.getControl().isEditable()) throw new IllegalStateException("Der Editor ist schreibgeschützt.");
    }

    private TableDocuments.Located current(Document snapshot) {
        return TableDocuments.at(snapshot, exportedCaret(editor))
                .orElseThrow(() -> new IllegalArgumentException("Bitte zuerst in eine Tabelle klicken."));
    }

    private void edit(Function<TableData, List<TableData>> operation) {
        editable(editor);
        Document snapshot = editor.getDocumentSnapshot();
        TableDocuments.Located located = current(snapshot);
        List<TableData> result = operation.apply(located.data());
        if (result != null && !result.equals(List.of(located.data()))) apply(snapshot, located, result);
    }

    private void checkUnchanged(Document before, String message) {
        editable(editor);
        Document now = editor.getDocumentSnapshot();
        if (!now.getText().equals(before.getText()) || !now.getDecorations().equals(before.getDecorations())) {
            throw new IllegalStateException(message);
        }
    }

    /** Only replace the affected table and keep the user's position and selection inside it. */
    private void apply(Document before, TableDocuments.Located located, List<TableData> result) {
        checkUnchanged(before, "Das Dokument wurde während der Tabellenaktion geändert. Bitte die Aktion erneut starten.");
        Document insertion = TableDocuments.tables(result);
        int length = insertion.getText().length();
        int caret = located.start() + Math.clamp(exportedCaret(editor) - located.start(), 0, length);
        Selection selected = editor.getControl().getSelection();
        Selection selection = Selection.UNDEFINED;
        if (selected.isDefined() && editor.getControl().getSkin() instanceof RichTextAreaSkin skin) {
            var buffer = skin.getViewModel().getTextBuffer();
            int start = buffer.getExportedPosition(selected.getStart());
            int end = buffer.getExportedPosition(selected.getEnd());
            if (start >= located.start() && end <= located.end()) {
                start = located.start() + Math.min(start - located.start(), length);
                end = located.start() + Math.min(end - located.start(), length);
                if (end > start) selection = new Selection(start, end);
            }
        }
        editor.replaceRange(located.start(), located.end(),
                new Document(insertion.getText(), insertion.getDecorations(), caret), selection);
        Platform.runLater(editor.getControl()::requestFocus);
    }

    public static void insert(MarkdownEditor editor, TableData table) {
        editable(editor);
        insert(editor, editor.getDocumentSnapshot(), exportedCaret(editor), table);
    }

    private static void insert(MarkdownEditor editor, Document source, int caret, TableData table) {
        editor.replaceRange(caret, caret, TableDocuments.insertion(source, caret, table), Selection.UNDEFINED);
        Platform.runLater(editor.getControl()::requestFocus);
    }

    private int index(String prompt, int maximum) {
        TextInputDialog dialog = new TextInputDialog("1");
        dialog.setTitle("Tabellenposition");
        dialog.setHeaderText(prompt);
        dialog.setContentText("Nummer (1–" + maximum + "):");
        String result = show(dialog).orElseThrow(Cancelled::new);
        try {
            int index = Integer.parseInt(result.strip()) - 1;
            return Objects.checkIndex(index, maximum);
        } catch (NumberFormatException | IndexOutOfBoundsException failure) {
            throw new IllegalArgumentException("Bitte eine Nummer zwischen 1 und " + maximum + " eingeben.");
        }
    }

    private static TableData clipboardTable() {
        return DelimitedTables.parse(Clipboard.getSystemClipboard().getString(), '\t');
    }

    private void copyRegion() {
        TableData table = current(editor.getDocumentSnapshot()).data();
        int firstRow = index("Erste Zeile", table.rows().size());
        int firstColumn = index("Erste Spalte", table.width());
        int lastRow = index("Letzte Zeile", table.rows().size());
        int lastColumn = index("Letzte Spalte", table.width());
        ClipboardContent content = new ClipboardContent();
        content.putString(DelimitedTables.write(table.region(firstRow, firstColumn, lastRow, lastColumn), '\t'));
        Clipboard.getSystemClipboard().setContent(content);
    }

    private List<TableData> pasteRegion(TableData table) {
        TableData cells = clipboardTable();
        int row = index("Erste Zielzeile (vorhandene Inhalte werden ersetzt)", table.rows().size());
        int column = index("Erste Zielspalte", table.width());
        return List.of(table.paste(row, column, cells));
    }

    private List<TableData> sort(TableData table) {
        TextInputDialog columnsDialog = new TextInputDialog("1");
        columnsDialog.setTitle("Sortierspalten");
        columnsDialog.setHeaderText("Spaltennummern nach Priorität, beispielsweise 1,3");
        String input = show(columnsDialog).orElseThrow(Cancelled::new);
        List<Integer> columns;
        try {
            columns = Arrays.stream(input.split(",", -1)).map(String::strip)
                    .map(Integer::parseInt).map(n -> n - 1).toList();
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("Bitte gültige Spaltennummern eingeben.");
        }
        ChoiceDialog<String> mode = new ChoiceDialog<>("Text aufsteigend", "Text aufsteigend",
                "Text absteigend", "Zahlen aufsteigend", "Zahlen absteigend");
        mode.setTitle("Sortierung (Kopfzeile bleibt erhalten)");
        return show(mode).map(value -> table.sort(columns, value.startsWith("Zahlen"),
                value.endsWith("absteigend"))).map(List::of).orElse(null);
    }

    private List<TableData> calculate(TableData table) {
        int column = index("Spalte berechnen (ohne Kopfzeile, leere Zellen werden ignoriert)", table.width());
        ChoiceDialog<String> choice = new ChoiceDialog<>("Summe", "Summe", "Mittelwert", "Minimum", "Maximum");
        choice.setTitle("Berechnung");
        choice.setHeaderText("Zahlenformat: Dezimalpunkt, keine Tausendertrennzeichen.");
        String mode = show(choice).orElseThrow(Cancelled::new);
        TableData.Calculation calculation = switch (mode) {
            case "Mittelwert" -> TableData.Calculation.AVERAGE;
            case "Minimum" -> TableData.Calculation.MINIMUM;
            case "Maximum" -> TableData.Calculation.MAXIMUM;
            default -> TableData.Calculation.SUM;
        };
        String result = table.calculate(column, calculation).toPlainString();
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION,
                "Ergebnis: " + result + "\nAls normalen Text in eine Zielzelle einsetzen? Deren bisheriger Inhalt wird ersetzt.",
                ButtonType.OK, ButtonType.CANCEL);
        alert.setHeaderText(mode);
        if (show(alert).orElse(ButtonType.CANCEL) != ButtonType.OK) return null;
        int row = index("Zielzeile für " + result, table.rows().size());
        int target = index("Zielspalte für " + result, table.width());
        return List.of(table.replaceCell(row, target, result));
    }

    private void join() {
        editable(editor);
        Document source = editor.getDocumentSnapshot();
        TableDocuments.Located first = current(source);
        int next = first.end();
        String text = source.getText();
        while (next < text.length() && (text.charAt(next) == '\n' || text.charAt(next) == '\r')) next++;
        if (next >= text.length()) throw new IllegalArgumentException("Keine unmittelbar folgende Tabelle vorhanden.");
        TableDocuments.Located second = TableDocuments.at(source, next)
                .orElseThrow(() -> new IllegalArgumentException("Keine unmittelbar folgende Tabelle vorhanden."));
        ChoiceDialog<String> choice = new ChoiceDialog<>("Zweite Kopfzeile weglassen",
                "Zweite Kopfzeile weglassen", "Zweite Kopfzeile als Daten behalten");
        choice.setTitle("Tabellen verbinden");
        String selection = show(choice).orElseThrow(Cancelled::new);
        TableData joined = first.data().join(second.data(), selection.equals("Zweite Kopfzeile weglassen"));
        apply(source, new TableDocuments.Located(first.start(), second.end(), first.data()), List.of(joined));
    }

    private File choose(boolean save) {
        FileChooser chooser = new FileChooser();
        chooser.getExtensionFilters().addAll(new FileChooser.ExtensionFilter("CSV", "*.csv"),
                new FileChooser.ExtensionFilter("TSV", "*.tsv"));
        return interaction.choose(chooser, owner.get(), save);
    }

    private char separator(File file) {
        if (file.getName().toLowerCase(Locale.ROOT).endsWith(".tsv")) return '\t';
        ChoiceDialog<String> choice = new ChoiceDialog<>("Komma", "Komma", "Semikolon", "Tabulator");
        choice.setTitle("Trennzeichen");
        choice.setHeaderText("Die erste Zeile wird als Tabellenkopf übernommen.");
        return switch (show(choice).orElseThrow(Cancelled::new)) {
            case "Semikolon" -> ';';
            case "Tabulator" -> '\t';
            default -> ',';
        };
    }

    private void importFile() {
        editable(editor);
        File file = choose(false);
        if (file == null) return;
        char separator = separator(file);
        Document before = editor.getDocumentSnapshot();
        int caret = exportedCaret(editor);
        Task<TableData> task = new Task<>() {
            @Override protected TableData call() throws Exception {
                if (Files.size(file.toPath()) > DelimitedTables.MAX_CHARACTERS * 4L) {
                    throw new IllegalArgumentException("Die Datei ist zu groß.");
                }
                return DelimitedTables.parse(Files.readString(file.toPath(), StandardCharsets.UTF_8), separator);
            }
        };
        task.setOnSucceeded(event -> {
            try {
                checkUnchanged(before, "Das Dokument wurde während des Imports geändert. Bitte den Import erneut starten.");
                insert(editor, before, caret, task.getValue());
            } catch (RuntimeException failure) {
                error(failure);
            }
        });
        task.setOnFailed(event -> error(task.getException()));
        interaction.start(task);
    }

    private void exportFile() {
        TableData table = current(editor.getDocumentSnapshot()).data();
        File file = choose(true);
        if (file == null) return;
        char separator = separator(file);
        Task<Void> task = new Task<>() {
            @Override protected Void call() throws Exception {
                DelimitedTables.writeFile(file.toPath(), table, separator);
                return null;
            }
        };
        task.setOnFailed(event -> error(task.getException()));
        interaction.start(task);
    }

    private static final class Cancelled extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }
}
