/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.*;
import java.util.List;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginTableEditsTest {
    private static final DocumentTable TABLE = new DocumentTable(List.of(
            List.of(new DocumentTable.Cell("a😀", DocumentTable.Alignment.CENTER), new DocumentTable.Cell("b", DocumentTable.Alignment.RIGHT)),
            List.of(new DocumentTable.Cell("c", DocumentTable.Alignment.LEFT), new DocumentTable.Cell("", DocumentTable.Alignment.JUSTIFY))));
    private static DocumentTableEdit edit(int position, DocumentTableEdit.Operation operation, DocumentTable table) {
        return new DocumentTableEdit("doc", 1, position, operation, table);
    }
    @org.junit.jupiter.params.ParameterizedTest(name = "{index} {0} → Plugin-Tabelle → {1}")
    @org.junit.jupiter.params.provider.MethodSource("adjacentBlocks")
    void pluginInsertReplaceRemoveRoundTripsKeepBothBlocks(String before, String after) {
        var parser = new de.richmarkdown.markdown.MarkdownParser();
        var writer = new de.richmarkdown.markdown.MarkdownWriter();
        var source = parser.parseInto(before + "\n\n" + after);
        int start = source.getText().indexOf("\n\n") + 2;
        var inserted = PluginTableEdits.apply(source, edit(start, DocumentTableEdit.Operation.INSERT, TABLE));
        assertEquals(TABLE, PluginTableEdits.read(inserted, new DocumentPosition("doc", 1, start), false).table());
        String saved = writer.write(inserted);
        assertEquals(before + "\n\n| a😀 | b |\n| :---: | ---: |\n| c |  |\n\n" + after, saved);
        var reopened = parser.parseInto(saved);
        var replacement = new DocumentTable(List.of(List.of(
                new DocumentTable.Cell("A|B", DocumentTable.Alignment.LEFT))));
        var replaced = PluginTableEdits.apply(reopened, edit(start + 3, DocumentTableEdit.Operation.REPLACE, replacement));
        assertEquals(before + "\n\n| A\\|B |\n| --- |\n\n" + after, writer.write(replaced));
        var removed = PluginTableEdits.apply(replaced, edit(start, DocumentTableEdit.Operation.REMOVE, null));
        assertEquals(writer.write(source), writer.write(removed));
        assertNull(PluginTableEdits.read(removed, new DocumentPosition("doc", 1, start), false).table());
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> adjacentBlocks() {
        var blocks = List.of("- Liste", "5. Nummer", "- [x] Aufgabe", "**😀 Text**");
        return blocks.stream().flatMap(before -> blocks.stream()
                .map(after -> org.junit.jupiter.params.provider.Arguments.of(before, after)));
    }

    @Test void insertsWholeParagraphsAndReadsUtf16CellBoundsAlignmentAndLiteralText() {
        var source = new Document("beforeafter");
        var result = PluginTableEdits.apply(source, edit(6, DocumentTableEdit.Operation.INSERT, TABLE));
        assertEquals("before\na😀\u200bb\u200bc\u200b\nafter", result.getText());
        var table = PluginTableEdits.read(result, new DocumentPosition("doc", 1, 8), true);
        assertEquals(TABLE, table.table()); assertEquals(7, table.start()); assertEquals(15, table.end()); assertTrue(table.readOnly());
        assertNull(PluginTableEdits.read(result, new DocumentPosition("doc", 1, 0), false).table());
        assertThrows(Exception.class, () -> PluginTableEdits.apply(result, edit(7, DocumentTableEdit.Operation.INSERT, TABLE)));
    }
    @Test void replacesAndRemovesWithoutChangingAdjacentStylesOrEmptyTail() {
        var style = TextDecoration.builder().presets().fontWeight(FontWeight.BOLD).fontSize(24).build();
        var paragraph = ParagraphDecoration.builder().presets().alignment(TextAlignment.CENTER).build();
        var source = new Document("one\ntwo\n", List.of(new DecorationModel(0, 8, style, paragraph), new DecorationModel(8, 0, style, paragraph)), 2);
        var inserted = PluginTableEdits.apply(source, edit(4, DocumentTableEdit.Operation.INSERT, TABLE));
        assertTrue(inserted.getDecorations().getLast().getLength() == 0);
        assertEquals(paragraph, inserted.getDecorations().getLast().getParagraphDecoration());
        assertEquals(style, inserted.getDecorations().getLast().getDecoration());
        var replacement = new DocumentTable(List.of(List.of(new DocumentTable.Cell("replacement", DocumentTable.Alignment.LEFT))));
        var replaced = PluginTableEdits.apply(inserted, edit(4, DocumentTableEdit.Operation.REPLACE, replacement));
        assertEquals("one\nreplacement\ntwo\n", replaced.getText());
        assertEquals(replacement, PluginTableEdits.read(replaced, new DocumentPosition("doc", 1, 4), false).table());
        var removed = PluginTableEdits.apply(replaced, edit(4, DocumentTableEdit.Operation.REMOVE, null));
        assertEquals("one\n\ntwo\n", removed.getText());
        assertNull(PluginTableEdits.read(removed, new DocumentPosition("doc", 1, 4), false).table());
        assertEquals(style, removed.getDecorations().getFirst().getDecoration());
        assertEquals(style, removed.getDecorations().getLast().getDecoration());
        assertThrows(Exception.class, () -> PluginTableEdits.apply(source, edit(0, DocumentTableEdit.Operation.REPLACE, replacement)));
    }
    @Test void roundTripsEmptySingleCellTableAndRemovalResetsParagraph() {
        var empty = new DocumentTable(List.of(List.of(new DocumentTable.Cell("", DocumentTable.Alignment.CENTER))));
        var result = PluginTableEdits.apply(new Document(""), edit(0, DocumentTableEdit.Operation.INSERT, empty));
        assertEquals(empty, PluginTableEdits.read(result, new DocumentPosition("doc", 1, 0), false).table());
        var removed = PluginTableEdits.apply(result, edit(0, DocumentTableEdit.Operation.REMOVE, null));
        assertEquals("", removed.getText());
        assertNull(PluginTableEdits.read(removed, new DocumentPosition("doc", 1, 0), false).table());
    }
    @Test void failsBeforeExpandingLargeTablesAndRejectsBrokenOrEmbeddedCellsAndAtomicCaret() {
        var text = TextDecoration.builder().presets().build();
        var huge = ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(65, 1)).build();
        var source = new Document("cell", List.of(new DecorationModel(0, 4, text, huge)), 0);
        assertThrows(Exception.class, () -> PluginTableEdits.read(source, new DocumentPosition("doc", 1, 0), false));
        assertThrows(Exception.class, () -> PluginTableEdits.apply(source, edit(0, DocumentTableEdit.Operation.INSERT, TABLE)));
        var table = ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(1, 2)).build();
        var broken = new Document("cell", List.of(new DecorationModel(0, 4, text, table)), 0);
        assertThrows(Exception.class, () -> PluginTableEdits.read(broken, new DocumentPosition("doc", 1, 0), false));
        var image = new Document("file:/x", List.of(new DecorationModel(0, 7, new ImageDecoration("file:/x"),
                ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(1, 1)).build())), 0);
        assertThrows(Exception.class, () -> PluginTableEdits.apply(image, edit(0, DocumentTableEdit.Operation.REPLACE, TABLE)));
        assertThrows(Exception.class, () -> PluginTableEdits.apply(new Document("a👨‍👩‍👧‍👦b"), edit(3, DocumentTableEdit.Operation.INSERT, TABLE)));
    }
    @Test void richCellsPreserveStylesLinksAlignmentAndRoundTripWithoutMarkdownParsing() {
        var cell = new DocumentTable.Cell("a😀b", DocumentTable.Alignment.RIGHT,
                List.of(new DocumentFormatting.Span(0, 4, true, true, true, null,
                        new DocumentFormatting.Style(null, 22.0, null, "#123456", "#ffffff80", "java"))),
                List.of(new DocumentLinks.Span(1, 3, "https://example.org")));
        var table = new DocumentTable(List.of(List.of(cell, new DocumentTable.Cell("", DocumentTable.Alignment.CENTER))));
        var document = PluginTableEdits.apply(new Document("beforeafter"), edit(6, DocumentTableEdit.Operation.INSERT, table));
        var plain = PluginTableEdits.read(document, new DocumentPosition("doc", 1, 7), false);
        assertTrue(plain.table().rows().getFirst().getFirst().formatting().isEmpty());
        var rich = PluginTableEdits.readRich(document, new DocumentPosition("doc", 1, 7), false);
        var readCell = rich.table().rows().getFirst().getFirst();
        assertEquals(cell.text(), readCell.text()); assertEquals(cell.alignment(), readCell.alignment());
        assertEquals(cell.links(), readCell.links()); assertFalse(readCell.formatting().isEmpty());
        assertTrue(readCell.formatting().stream().allMatch(span -> span.italic() && span.underline()
                && span.style().weight() == DocumentFormatting.Weight.BOLD && span.style().fontSize() == 22.0
                && span.style().foreground().equals("#123456ff") && span.style().background().equals("#ffffff80")));
        var replaced = PluginTableEdits.apply(document, edit(7, DocumentTableEdit.Operation.REPLACE, rich.table()));
        assertEquals(rich.table(), PluginTableEdits.readRich(replaced, new DocumentPosition("doc", 1, 7), false).table());
        var splitEmoji = new DocumentTable.Cell("👨‍👩‍👧‍👦", DocumentTable.Alignment.LEFT,
                List.of(new DocumentFormatting.Span(0, 2, true, null, null, null)), List.of());
        assertThrows(Exception.class, () -> PluginTableEdits.apply(new Document(""), edit(0, DocumentTableEdit.Operation.INSERT,
                new DocumentTable(List.of(List.of(splitEmoji))))));
    }
    @Test void limitsHostFormattingAndLinksBeforeReturningRichCellsToPlugins() {
        var position = new DocumentPosition("doc", 1, 0);
        assertNull(PluginTableEdits.readRich(new Document("plain"), position, false).table());
        var valid = PluginTableEdits.readRich(styledCell(DocumentTable.MAX_SPANS / 2, "https://example.org/"),
                position, true);
        assertTrue(valid.readOnly());
        var cell = valid.table().rows().getFirst().getFirst();
        assertEquals(DocumentTable.MAX_SPANS / 2, cell.links().size());
        assertEquals(DocumentTable.MAX_SPANS / 2, cell.formatting().size());
        for (Document source : List.of(styledCell(DocumentTable.MAX_SPANS + 1, null),
                styledCell(DocumentTable.MAX_SPANS / 2 + 1, "https://example.org/"),
                styledCell(20, "https://example.org/" + "a".repeat(1800)))) {
            assertNotNull(PluginTableEdits.read(source, position, false).table());
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> PluginTableEdits.readRich(source, position, false));
            assertEquals("Table metadata exceeds limit", failure.getMessage());
        }
    }

    private static Document styledCell(int length, String url) {
        var paragraph = ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(1, 1)).build();
        var runs = new java.util.ArrayList<DecorationModel>();
        for (int i = 0; i < length; i++) {
            var style = TextDecoration.builder().presets().url(url == null ? null : url + i).build();
            runs.add(new DecorationModel(i, 1, style, paragraph));
        }
        return new Document("x".repeat(length), runs, 0);
    }

    @Test void structurePaginationIncludesListsHeadingsTablesAndExplicitEmptyFinalParagraph() {
        var inserted = PluginTableEdits.apply(new Document("title\nbody\n"), edit(6, DocumentTableEdit.Operation.INSERT, TABLE));
        var heading = new DocumentParagraphFormatting("doc", 1, List.of(new DocumentParagraphFormatting.Span(0, 6,
                new DocumentParagraphFormatting.Style(2, null, null, null, null, null, null, null, null))));
        var source = PluginParagraphEdits.apply(inserted, heading);
        var first = PluginDocumentStructure.read(source, new DocumentStructure.Query("doc", 1, 0, 2), true);
        assertEquals(2, first.paragraphs().size()); assertTrue(first.hasMore()); assertTrue(first.readOnly());
        assertEquals(2, first.paragraphs().getFirst().headingLevel());
        assertEquals(2, first.paragraphs().getLast().tableRows()); assertEquals(2, first.paragraphs().getLast().tableColumns());
        var second = PluginDocumentStructure.read(source, new DocumentStructure.Query("doc", 1, first.nextStart(), 2), true);
        assertFalse(second.hasMore()); assertEquals(source.getText().length(), second.nextStart());
        assertEquals(second.totalLength(), second.paragraphs().getLast().start());
        assertEquals(second.totalLength(), second.paragraphs().getLast().end());
        var many = new Document("p\n".repeat(600));
        var page = PluginDocumentStructure.read(many, new DocumentStructure.Query("doc", 1, 0, 256), false);
        assertEquals(256, page.paragraphs().size()); assertEquals(512, page.nextStart()); assertTrue(page.hasMore());
        assertEquals(0, page.paragraphs().getFirst().headingLevel());
    }
}
