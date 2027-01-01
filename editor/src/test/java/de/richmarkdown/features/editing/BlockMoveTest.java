package de.richmarkdown.features.editing;

import com.gluonhq.richtextarea.Selection;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.ImageDecoration;
import java.util.ArrayList;
import com.gluonhq.richtextarea.model.TableDecoration;
import de.richmarkdown.features.tables.TableData;
import de.richmarkdown.features.tables.TableDocuments;
import de.richmarkdown.markdown.MarkdownParser;
import java.util.List;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BlockMoveTest {
    @Test void partialSelectionMovesTogetherInEitherDirection() {
        var source = new Document("A\nBeta\nGamma\nD");
        var selection = new Selection(3, 10);
        var up = BlockMove.plan(source, 3, selection, false, -1);
        assertEquals("Beta\nGamma\nA\n", up.replacement().getText());
        assertEquals(1, up.replacement().getCaretPosition());
        assertEquals(new Selection(1, 8), up.selection());
        var down = BlockMove.plan(source, 10, selection, false, 1);
        assertEquals("D\nBeta\nGamma", down.replacement().getText());
        assertEquals(12, down.replacement().getCaretPosition());
        assertEquals(new Selection(5, 12), down.selection());
    }

    @Test void rangesStopAtStructuralBoundaries() {
        var source = new MarkdownParser().parseInto("Before\n\n# Title\n\nAfter");
        assertNull(BlockMove.plan(source, 0, Selection.UNDEFINED, false, -1));
        assertNull(BlockMove.plan(source, 0, Selection.UNDEFINED, true, 1));
        assertNull(BlockMove.plan(source, 0, new Selection(0, source.getText().length()), false, 1));
        assertNull(BlockMove.plan(new Document(""), 0, Selection.UNDEFINED, false, 1));
        assertThrows(IllegalArgumentException.class, () -> BlockMove.plan(source, 0, Selection.UNDEFINED, false, 0));
    }

    @Test void siblingsMoveWithoutCrossingTheirParent() {
        var source = new MarkdownParser().parseInto("- A\n  - Child\n  - Other\n- B\n- C");
        var text = source.getText();
        int child = text.indexOf("Child");
        assertNull(BlockMove.plan(source, child, Selection.UNDEFINED, false, -1));
        var down = BlockMove.plan(source, child, Selection.UNDEFINED, false, 1);
        assertEquals("Other\nChild\n", down.replacement().getText());
        var up = BlockMove.plan(source, text.indexOf("B"), Selection.UNDEFINED, false, -1);
        assertEquals("B\nA\nChild\nOther\n", up.replacement().getText());
        var multiple = BlockMove.plan(source, child, new Selection(child, text.lastIndexOf("C")), false, 1);
        assertEquals("C\nA\nChild\nOther\nB", multiple.replacement().getText().strip());
    }

    @Test void columnsCarryWidthsAndAlignments() {
        var table = new TableData(List.of(List.of(new TableData.Cell("A"),
                new TableData.Cell("B", List.of(), TextAlignment.RIGHT))));
        var style = new TableDecoration(1, 2, new TextAlignment[][]{{TextAlignment.LEFT, TextAlignment.RIGHT}},
                new double[]{1, 3});
        var moved = TableDocuments.moved(table, style, true, 0, 0, 1);
        var result = moved.getDecorations().getFirst().getParagraphDecoration().getTableDecoration();
        assertArrayEquals(new double[]{3, 1}, result.getColumnWidths());
        assertEquals(TextAlignment.RIGHT, result.getCellAlignment()[0][0]);
        assertNull(BlockMove.plan(moved, 0, Selection.UNDEFINED, false, 1));
        assertNull(BlockMove.plan(moved, 0, Selection.UNDEFINED, true, -1));
        assertNull(BlockMove.plan(moved, 2, Selection.UNDEFINED, true, 1));
    }

    @Test void mixedSelectionAndMalformedTableAreRejected() {
        var table = TableDocuments.tables(List.of(TableData.plain(List.of(List.of("A", "B"), List.of("x", "y")))));
        var source = DocumentEdits.join(table, List.of(new Document("Before\n"), table, new Document("\nAfter")), 0);
        int start = source.getText().indexOf("A");
        int end = source.getText().length();
        assertNull(BlockMove.plan(source, 0, new Selection(0, end), false, 1));
        assertNull(BlockMove.plan(source, start, new Selection(start, end), true, 1));
        assertNull(BlockMove.plan(source, 0, new Selection(start, start + 1), true, 1));
        assertNull(BlockMove.plan(source, end, new Selection(start, start + 1), true, 1));
        var malformed = new Document("ABCD", table.getDecorations(), 0);
        assertNull(BlockMove.plan(malformed, 0, Selection.UNDEFINED, true, 1));
    }

    @Test void differentListKindsAndProseAreBoundaries() {
        var source = new MarkdownParser().parseInto("- A\n1. B\n\nText");
        int second = source.getText().indexOf("B");
        assertNull(BlockMove.plan(source, 0, Selection.UNDEFINED, false, 1));
        assertNull(BlockMove.plan(source, 0, new Selection(0, second + 1), false, 1));
        assertNull(BlockMove.plan(source, second, new Selection(second, source.getText().length()), false, 1));
    }

    @Test void selectionEndingAtNextRowDoesNotIncludeIt() {
        var table = TableDocuments.tables(List.of(TableData.plain(List.of(List.of("H"), List.of("A"),
                List.of("B"), List.of("C")))));
        var move = BlockMove.plan(table, 4, new Selection(2, 4), false, 1);
        assertEquals("H\u200bB\u200bA\u200bC", move.replacement().getText());
        assertEquals(new Selection(4, 6), move.selection());
        assertEquals(6, move.replacement().getCaretPosition());
    }

    @Test void numberedParentKeepsItsStartAndChildStyle() {
        var source = new MarkdownParser().parseInto("7. A\n  - Child\n8. B");
        var moved = BlockMove.plan(source, 0, Selection.UNDEFINED, false, 1);
        assertEquals("B\nA\nChild", moved.replacement().getText().strip());
        assertEquals(7, moved.replacement().getDecorations().getFirst().getParagraphDecoration().getStartNumber());
    }

    @Test void blankLastParagraphCanMoveBeforePrecedingText() {
        var move = BlockMove.plan(new Document("A\n"), 2, Selection.UNDEFINED, false, -1);
        assertEquals("\nA", move.replacement().getText());
        assertEquals(0, move.replacement().getCaretPosition());
    }

    @Test void numberedListRetainsOriginalStartAfterMiddleMove() {
        var source = new MarkdownParser().parseInto("5. A\n  - Child\n6. B\n7. C");
        var move = BlockMove.plan(source, source.getText().indexOf("B"), Selection.UNDEFINED, false, 1);
        assertEquals("C\nB", move.replacement().getText().strip());
        assertEquals(5, move.replacement().getDecorations().getFirst().getParagraphDecoration().getStartNumber());
        var mixed = new MarkdownParser().parseInto("- A\n5. B\n6. C");
        assertEquals(5, BlockMove.plan(mixed, mixed.getText().indexOf("B"), Selection.UNDEFINED, false, 1)
                .replacement().getDecorations().getFirst().getParagraphDecoration().getStartNumber());
    }

    @Test void selectionCannotInventMissingParent() {
        var source = new MarkdownParser().parseInto("  - Child\n- A\n- B");
        assertNull(BlockMove.plan(source, 0, new Selection(0, source.getText().indexOf("B")), false, 1));
    }

    @Test void lastRowBoundaryAndCellSelectionFollowTheMove() {
        var table = TableDocuments.tables(List.of(TableData.plain(List.of(List.of("H", "I"),
                List.of("A", "B"), List.of("C", "D")))));
        var move = BlockMove.plan(table, 8, new Selection(4, 8), false, 1);
        assertEquals(new Selection(8, 11), move.selection());
        assertEquals(11, move.replacement().getCaretPosition());
        var column = BlockMove.plan(table, 5, new Selection(4, 5), true, 1);
        assertEquals(new Selection(6, 7), column.selection());
        assertEquals(7, column.replacement().getCaretPosition());
    }

    @Test void tableAndTextCannotBeSwapped() {
        var source = new MarkdownParser().parseInto("Text\n\n| A | B |\n|---|---|\n| x | y |");
        int start = source.getText().indexOf("A");
        assertNull(BlockMove.plan(source, start - 1, Selection.UNDEFINED, false, 1));
        assertNull(BlockMove.plan(source, 0, new Selection(0, start + 1), false, 1));
    }

    @Test void numberedChildrenStayInsideTheirParent() {
        var source = new MarkdownParser().parseInto("- Parent\n  3. One\n  4. Two\n- Next");
        int first = source.getText().indexOf("One");
        var move = BlockMove.plan(source, first, Selection.UNDEFINED, false, 1);
        assertEquals("Two\nOne", move.replacement().getText().strip());
        assertEquals(3, move.replacement().getDecorations().getFirst().getParagraphDecoration().getStartNumber());
        assertNull(BlockMove.plan(source, first, Selection.UNDEFINED, false, -1));
    }

    @Test void missingParentAfterRegularParagraphCannotAbsorbProse() {
        var list = new MarkdownParser().parseInto("  - Child\n- A\n- B");
        var source = DocumentEdits.join(list, List.of(new Document("Text\n"), list), 0);
        int start = source.getText().indexOf("Child");
        assertNull(BlockMove.plan(source, start, new Selection(start, source.getText().indexOf("B")), false, 1));
    }

    @Test void partialDecorationDoesNotTurnImageIntoProse() {
        var image = new DecorationModel(1, 1,
                new ImageDecoration("file:/tmp/image.png"), null);
        var source = new Document("AB\nC", List.of(image), 0);
        assertNull(BlockMove.plan(source, 0, Selection.UNDEFINED, false, 1));
    }

    @Test void numberedMovePreservesInlineRunsWithMissingParagraphDecoration() {
        var source = new MarkdownParser().parseInto("5. First\n6. Second");
        var runs = new ArrayList<>(source.getDecorations());
        var first = runs.removeFirst();
        var childStyle = ParagraphDecoration.builder()
                .fromDecoration(first.getParagraphDecoration())
                .graphicType(ParagraphDecoration.GraphicType.BULLETED_LIST).build();
        runs.addFirst(new DecorationModel(2, first.getLength() - 2,
                first.getDecoration(), null));
        runs.addFirst(new DecorationModel(1, 1, first.getDecoration(), childStyle));
        runs.addFirst(new DecorationModel(0, 1,
                first.getDecoration(), first.getParagraphDecoration()));
        var move = BlockMove.plan(new Document(source.getText(), runs, 0), 0, Selection.UNDEFINED, false, 1);
        assertEquals("Second\nFirst", move.replacement().getText().strip());
        assertTrue(move.replacement().getDecorations().stream().anyMatch(run -> run.getParagraphDecoration() == null));
    }

    @Test void tableCannotBeTreatedAsSiblingOfListItem() {
        var list = new MarkdownParser().parseInto("- First\n- Second");
        var table = TableDocuments.tables(List.of(TableData.plain(List.of(List.of("H"), List.of("A")))));
        // A pasted table may also carry a list marker. Its grid still takes precedence.
        var runs = table.getDecorations().stream().map(run -> {
            var style = ParagraphDecoration.builder()
                    .fromDecoration(run.getParagraphDecoration())
                    .graphicType(ParagraphDecoration.GraphicType.BULLETED_LIST).build();
            return new DecorationModel(run.getStart(), run.getLength(),
                    run.getDecoration(), style);
        }).toList();
        var marked = new Document(table.getText(), runs, 0);
        var source = DocumentEdits.join(list, List.of(list, new Document("\n"), marked), 0);
        assertNull(BlockMove.plan(source, source.getText().indexOf("Second"), Selection.UNDEFINED, false, 1));
    }
}
