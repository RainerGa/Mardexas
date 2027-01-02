package de.richmarkdown.features.tables;

import de.richmarkdown.markdown.*;
import de.richcalcarea.core.model.CellAddress;
import de.richcalcarea.core.model.CellRange;
import de.richcalcarea.core.model.CellStyle;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CalculationTableTest {
    @Test void boldHeaderIsVisibleInMarkdownAndCanBeToggledOff() {
        var parser = new MarkdownParser();
        var writer = new MarkdownWriter();
        var input = parser.parseInto("| Name | Betrag |\n| --- | --- |\n| Atlas | 120 |");
        var source = TableDocuments.at(input, 0).orElseThrow();
        var book = CalculationTable.open(source, null);
        var header = new CellRange(0, 0, 0, 30);
        book.activeSheet().model().setStyleRange(header, CellStyle.DEFAULT.withBold(true));
        var document = CalculationTable.document(book, source);
        var visible = TableDocuments.at(document, 0).orElseThrow().data();
        var style = (com.gluonhq.richtextarea.model.TextDecoration)
                visible.rows().getFirst().getFirst().decorations().getFirst().getDecoration();
        assertEquals(javafx.scene.text.FontWeight.BOLD, style.getFontWeight());
        var markdown = writer.write(document);
        assertTrue(markdown.contains("| **Name** | **Betrag** |"));
        assertTrue(markdown.contains("| Atlas | 120 |"));
        var restored = TableDocuments.at(parser.parseInto(markdown), 0).orElseThrow();
        var reopened = CalculationTable.open(restored, null);
        reopened.activeSheet().model().setStyleRange(header, CellStyle.DEFAULT);
        assertTrue(writer.write(CalculationTable.document(reopened, restored)).contains("| Name | Betrag |"));
    }

    @Test void markdownBoldIsImportedAndPartialBoldIsPreserved() {
        var input = new MarkdownParser().parseInto("| **Name** | Betrag |\n| --- | --- |\n| **Atlas** GmbH | 120 |");
        var source = TableDocuments.at(input, 0).orElseThrow();
        var book = CalculationTable.open(source, null);
        assertTrue(book.activeSheet().model().getCellInternal(CellAddress.parse("A1")).style().bold());
        assertTrue(new MarkdownWriter().write(CalculationTable.document(book, source)).contains("**Atlas** GmbH"));
    }

    @Test void caretFollowsCellAfterColumnGrowthAndShorterText() {
        var input = new MarkdownParser().parseInto("Text\n\n| Name |\n| --- |\n| Atlas |");
        int caret = input.getText().indexOf("Atlas") + 4;
        var source = TableDocuments.at(input, caret).orElseThrow();
        var book = CalculationTable.open(source, null);
        var model = book.activeSheet().model();
        model.setRawInput(CellAddress.parse("B1"), "Ort");
        model.setRawInput(CellAddress.parse("A2"), "A");
        var result = CalculationTable.document(book, source);
        assertEquals(source.start() + result.getText().indexOf("A") + 1,
                CalculationTable.resultCaret(source, result, caret));
        assertEquals(source.start(), CalculationTable.resultCaret(source, result, 0));
    }

    @Test void boldHeaderRowPreservesTableSize() {
        assertFormattingRoundTrip(new CellRange(0, 0, 0, 499), new CellAddress(0, 499));
    }

    @Test void boldColumnPreservesTableSize() {
        assertFormattingRoundTrip(new CellRange(0, 0, 999, 0), new CellAddress(999, 0));
    }

    private void assertFormattingRoundTrip(CellRange selection, CellAddress last) {
        var parser = new MarkdownParser();
        var input = parser.parseInto("| Name | Betrag | Ort |\n| --- | --- | --- |\n| Atlas | 120 | |");
        var source = TableDocuments.at(input, 0).orElseThrow();
        var book = CalculationTable.open(source, null);
        book.activeSheet().model().setStyleRange(selection, CellStyle.DEFAULT.withBold(true));
        var markdown = new MarkdownWriter().write(CalculationTable.document(book, source));
        var restored = TableDocuments.at(parser.parseInto(markdown), 0).orElseThrow();
        assertEquals(3, restored.data().width());
        assertEquals(2, restored.data().rows().size());
        var reopened = CalculationTable.open(restored, null);
        var model = reopened.activeSheet().model();
        assertTrue(model.getCellInternal(CellAddress.parse("A1")).style().bold());
        assertTrue(model.getCellInternal(last).style().bold());
        assertEquals("120", model.getRawInput(CellAddress.parse("B2")));
        model.setRawInput(CellAddress.parse("D3"), "=\"\"");
        var expanded = CalculationTable.display(reopened, restored);
        assertEquals(4, expanded.width());
        assertEquals(3, expanded.rows().size());
    }

    @Test void markdownRoundTrip() {
        var parser = new MarkdownParser();
        var input = parser.parseInto("| Projekt | Betrag |\n| --- | ---: |\n| **Atlas** | 120 |");
        var source = TableDocuments.at(input, 0).orElseThrow();
        var book = CalculationTable.open(source, null);
        var address = CellAddress.parse("B3");
        book.activeSheet().model().setRawInput(address, "=B2*3");
        var text = new MarkdownWriter().write(CalculationTable.document(book, source));
        assertTrue(text.contains("360"));
        assertTrue(text.contains("**Atlas**"));
        assertTrue(text.contains("<!-- richcalcarea:v1 "));
        var restored = TableDocuments.at(parser.parseInto(text), 0).orElseThrow();
        var model = CalculationTable.open(restored, null).activeSheet().model();
        assertEquals("=B2*3", model.getRawInput(address));
        model.setRawInput(CellAddress.parse("B2"), "80");
        assertEquals(240, model.getValue(address).numberValue().intValueExact());
    }
}
