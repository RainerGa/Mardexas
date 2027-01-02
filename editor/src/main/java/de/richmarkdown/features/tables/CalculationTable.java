package de.richmarkdown.features.tables;

import com.gluonhq.richtextarea.model.*;
import de.richcalcarea.core.format.CellFormatter;
import de.richcalcarea.core.io.WorkbookIO;
import de.richcalcarea.core.model.*;
import de.richmarkdown.markdown.CalculationDecoration;
import javafx.scene.control.*;
import javafx.scene.text.TextAlignment;
import javafx.scene.text.FontWeight;
import javafx.stage.Window;
import java.io.IOException;
import java.util.*;

final class CalculationTable {
    private CalculationTable() {}

    static Workbook open(TableDocuments.Located source, Window owner) {
        Workbook book = new Workbook();
        var model = book.activeSheet().model();
        model.setLocale(Locale.getDefault());
        if (source == null) return book;
        if (source.decoration() instanceof CalculationDecoration calculation) {
            try {
                Workbook restored = WorkbookIO.decode(Base64.getDecoder().decode(calculation.data())).restore();
                var expected = display(restored, source);
                if (sameText(expected, source.data())) return restored;
                var choice = choose(owner, "Die sichtbare Tabelle weicht von der gespeicherten Kalkulation ab.",
                        "Gespeicherte Kalkulation", "Sichtbare Werte");
                if (choice == ButtonType.CANCEL) return null;
                if (choice == ButtonType.OK) return restored;
            } catch (IOException | IllegalArgumentException ex) {
                if (choose(owner, "Die Kalkulationsdaten sind beschädigt.", "Sichtbare Werte", "Abbrechen")
                        != ButtonType.OK) return null;
            }
        }
        var rows = source.data().rows();
        Map<CellAddress, String> values = new LinkedHashMap<>();
        List<CellAddress> boldCells = new ArrayList<>();
        for (int row = 0; row < rows.size(); row++) {
            for (int col = 0; col < source.data().width(); col++) {
                String text = rows.get(row).get(col).text();
                if (text.isEmpty()) continue;
                boolean literal = row == 0 || text.startsWith("=") || text.startsWith("'")
                        || text.matches("0[0-9]+");
                var address = new CellAddress(row, col);
                values.put(address, literal ? "'" + text : text);
                if (fullyBold(rows.get(row).get(col))) boldCells.add(address);
            }
        }
        model.replaceAll(values, model.locale());
        for (var address : boldCells) {
            model.setStyle(address, CellStyle.DEFAULT.withBold(true));
        }
        return book;
    }

    private static boolean fullyBold(TableData.Cell cell) {
        return !cell.decorations().isEmpty() && cell.decorations().stream().allMatch(run ->
                run.getDecoration() instanceof TextDecoration text && text.getFontWeight() == FontWeight.BOLD);
    }

    private static TableData.Cell withBold(TableData.Cell cell, boolean bold) {
        if (cell.text().isEmpty() || fullyBold(cell) == bold) return cell;
        var weight = bold ? FontWeight.BOLD : FontWeight.NORMAL;
        var runs = cell.decorations();
        if (runs.isEmpty()) runs = List.of(DecorationModel.createDefaultDecorationModel(cell.text().length()));
        var updated = runs.stream().map(run -> {
            if (!(run.getDecoration() instanceof TextDecoration text)) return run;
            var style = TextDecoration.builder().fromDecoration(text).fontWeight(weight).build();
            return new DecorationModel(run.getStart(), run.getLength(), style, run.getParagraphDecoration());
        }).toList();
        return new TableData.Cell(cell.text(), updated, cell.alignment());
    }

    private static ButtonType choose(Window owner, String reason, String first, String second) {
        var option = new ButtonType(first);
        Alert alert = new Alert(Alert.AlertType.CONFIRMATION, reason, option, new ButtonType(second), ButtonType.CANCEL);
        alert.initOwner(owner);
        var selected = alert.showAndWait().orElse(ButtonType.CANCEL);
        return selected == option ? ButtonType.OK : selected;
    }

    private static boolean sameText(TableData a, TableData b) {
        return a.rows().stream().map(row -> row.stream().map(TableData.Cell::text).toList()).toList()
                .equals(b.rows().stream().map(row -> row.stream().map(TableData.Cell::text).toList()).toList());
    }

    static TableData display(Workbook book, TableDocuments.Located source) {
        var model = book.sheet(0).model();
        int height = source == null ? 1 : source.data().rows().size();
        int width = source == null ? 1 : source.data().width();
        // Row and column formatting creates empty cells beyond the Markdown table.
        // Keep their styles in the workbook, but grow the table only for input.
        for (var entry : model.allCells().entrySet()) {
            if (entry.getValue().rawInput().isEmpty()) continue;
            height = Math.max(height, entry.getKey().row() + 1);
            width = Math.max(width, entry.getKey().col() + 1);
        }
        if ((long) height * width > TableData.MAX_CELLS) throw new IllegalArgumentException("Tabelle zu groß.");
        List<List<TableData.Cell>> rows = new ArrayList<>();
        for (int row = 0; row < height; row++) {
            List<TableData.Cell> cells = new ArrayList<>();
            for (int col = 0; col < width; col++) {
                var cell = model.getCellInternal(new CellAddress(row, col));
                String value = cell == null ? "" : CellFormatter.format(cell, model.locale());
                TableData.Cell old = source != null && row < source.data().rows().size() && col < source.data().width()
                        ? source.data().rows().get(row).get(col) : null;
                var visible = old != null && old.text().equals(value) ? old
                        : new TableData.Cell(value, List.of(), old == null ? TextAlignment.LEFT : old.alignment());
                cells.add(withBold(visible, cell != null && cell.style().bold()));
            }
            rows.add(cells);
        }
        return new TableData(rows);
    }

    static int resultCaret(TableDocuments.Located source, Document result, int caret) {
        if (caret < source.start() || caret > source.end()) return source.start();
        int offset = caret - source.start();
        var updated = TableDocuments.at(result, 0).orElseThrow().data();
        int position = source.start();
        for (int row = 0; row < source.data().rows().size(); row++) {
            for (int col = 0; col < source.data().width(); col++) {
                int oldLength = source.data().rows().get(row).get(col).text().length();
                int newLength = updated.rows().get(row).get(col).text().length();
                if (offset <= oldLength) return position + Math.min(offset, newLength);
                offset -= oldLength + 1;
                position += newLength + 1;
            }
            for (int col = source.data().width(); col < updated.width(); col++) {
                position += updated.rows().get(row).get(col).text().length() + 1;
            }
        }
        return source.start();
    }

    static Document document(Workbook book, TableDocuments.Located source) {
        return decorate(TableDocuments.tables(List.of(display(book, source))), book);
    }

    static Document decorate(Document table, Workbook book) {
        try {
            String data = Base64.getEncoder().encodeToString(WorkbookIO.encode(book.snapshot()));
            if (data.length() > 16_777_216) throw new IllegalArgumentException("Kalkulation zu groß.");
            var runs = table.getDecorations().stream().map(run -> {
                var paragraph = run.getParagraphDecoration();
                if (paragraph == null || !paragraph.hasTableDecoration()) return run;
                var decoration = new CalculationDecoration(paragraph.getTableDecoration().getCellAlignment(), data);
                var updated = ParagraphDecoration.builder().fromDecoration(paragraph).tableDecoration(decoration).build();
                return new DecorationModel(run.getStart(), run.getLength(), run.getDecoration(), updated);
            }).toList();
            return new Document(table.getText(), runs, table.getCaretPosition());
        } catch (IOException ex) {
            throw new IllegalArgumentException("Kalkulation konnte nicht gespeichert werden.", ex);
        }
    }
}
