/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.tables;

import de.richmarkdown.markdown.*;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import static org.junit.jupiter.api.Assertions.*;

class TableNeighborTest {
    private static final String HEADER = "| **Name** | Menge | Notiz |\n| --- | ---: | :---: |";
    private static final String BETA = "| Beta | 10 | `x\\|y` |";
    private static final String ALPHA = "| Alpha | 2 |  |";
    private static final String GRID = lines(HEADER, BETA, ALPHA);
    private final MarkdownParser parser = new MarkdownParser();
    private final MarkdownWriter writer = new MarkdownWriter();

    private record Neighbor(String name, String markdown, Class<? extends Block> type, int count) {
        Neighbor(String name, String markdown, Class<? extends Block> type) {
            this(name, markdown, type, 1);
        }

        @Override public String toString() { return name; }
    }

    private static final List<Neighbor> NEIGHBORS = List.of(
            new Neighbor("Dokumentgrenze", "", null, 0),
            new Neighbor("Absatz", "Ein Absatz", ParagraphBlock.class),
            new Neighbor("Formatierung", "**Fett** und *kursiv*", ParagraphBlock.class),
            new Neighbor("Überschrift", "## Abschnitt", HeadingBlock.class),
            new Neighbor("Aufzählung", "- Eins\n- Zwei", ListItemBlock.class, 2),
            new Neighbor("Nummerierung", "7. Sieben\n8. Acht", ListItemBlock.class, 2),
            new Neighbor("Unterpunkte", "- Oben\n  - Unten\n- Danach", ListItemBlock.class, 3),
            new Neighbor("Gemischte Liste", "1. Oben\n  - Unten\n2. Danach", ListItemBlock.class, 3),
            new Neighbor("Aufgaben", "- [ ] Offen\n- [x] Fertig", ListItemBlock.class, 2),
            new Neighbor("Zitat", "> Quelle", QuoteBlock.class),
            new Neighbor("Codeblock", "```text\n| kein | Raster |\n| --- | --- |\n```", CodeBlockBlock.class),
            new Neighbor("Trennlinie", "---", HorizontalRuleBlock.class),
            new Neighbor("Link", "[Dokument](https://example.org/a)", ParagraphBlock.class),
            new Neighbor("Unicode", "😀 ÄΩ 日本語", ParagraphBlock.class),
            new Neighbor("Bild", "![](images/picture.png)", ImageBlock.class),
            new Neighbor("Zweite Tabelle", "| Kopf |\n| --- |\n| Wert |", TableBlock.class));

    static Stream<Arguments> contexts() {
        return NEIGHBORS.stream().flatMap(before -> NEIGHBORS.stream().map(after -> Arguments.of(before, after)));
    }

    private static String surround(Neighbor before, String grid, Neighbor after) {
        return String.join("\n\n", Stream.of(before.markdown(), grid, after.markdown())
                .filter(part -> !part.isEmpty()).toList());
    }

    @ParameterizedTest(name = "{index} {0} → Tabelle → {1}")
    @MethodSource("contexts")
    void preservesBothNeighborsAndEveryCell(Neighbor before, Neighbor after) {
        String source = surround(before, GRID, after);
        var document = parser.parseInto(source);
        String saved = writer.write(document);
        assertEquals(source, saved);
        var reopened = parser.parseInto(saved);
        assertEquals(document.getText(), reopened.getText());
        assertEquals(saved, writer.write(reopened));
        var blocks = parser.parse(saved).getBlocks().stream()
                .filter(block -> !(block instanceof ParagraphBlock p && p.getInlines().isEmpty())).toList();
        assertEquals(before.count() + 1 + after.count(), blocks.size());
        for (int i = 0; i < before.count(); i++) assertInstanceOf(before.type(), blocks.get(i));
        for (int i = 0; i < after.count(); i++) assertInstanceOf(after.type(), blocks.get(before.count() + 1 + i));
        var grid = assertInstanceOf(TableBlock.class, blocks.get(before.count()));
        assertEquals(3, grid.getRows());
        assertEquals(3, grid.getColumns());
        assertEquals("Name", grid.getCellText(0, 0));
        assertTrue(grid.getCell(0, 0).getFirst().isBold());
        assertEquals("x|y", grid.getCellText(1, 2));
        assertTrue(grid.getCell(1, 2).getFirst().isCode());
        var located = TableDocuments.at(reopened, reopened.getText().indexOf("Name")).orElseThrow();
        assertEquals("Name\u200bMenge\u200bNotiz\u200bBeta\u200b10\u200bx|y\u200bAlpha\u200b2\u200b",
                reopened.getText().substring(located.start(), located.end()));
        for (var row : located.data().rows()) {
            assertEquals(List.of(TextAlignment.LEFT, TextAlignment.RIGHT, TextAlignment.CENTER),
                    row.stream().map(TableData.Cell::alignment).toList());
        }
    }

    static Stream<Arguments> adjoiningLists() {
        var lists = NEIGHBORS.stream().filter(n -> n.type() == ListItemBlock.class).toList();
        return lists.stream().flatMap(before -> lists.stream().flatMap(after -> Stream.of("\n", "\r\n", "\r")
                .map(ending -> Arguments.of(before, after, ending))));
    }

    @ParameterizedTest(name = "{index} {0} → Tabelle ohne Leerzeilen → {1}")
    @MethodSource("adjoiningLists")
    void directListBoundariesDoNotAbsorbTableRows(Neighbor before, Neighbor after, String ending) {
        String source = lines(before.markdown(), GRID, after.markdown()).replace("\n", ending);
        var document = parser.parseInto(source);
        var table = TableDocuments.at(document, document.getText().indexOf("Name")).orElseThrow();
        assertEquals(3, table.data().rows().size());
        assertEquals(3, table.data().width());
        assertEquals("x|y", table.data().rows().get(1).get(2).text());
        assertEquals(surround(before, GRID, after), writer.write(document));
        var changed = TableDocuments.replace(document, table, List.of(table.data().sort(1, true, false)));
        String expected = surround(before, lines(HEADER, ALPHA, BETA), after);
        assertEquals(expected, writer.write(changed));
        assertEquals(expected, writer.write(parser.parseInto(expected)));
    }

    static Stream<Arguments> blocksWithPipes() {
        var following = List.of(
                new Neighbor("Aufzählung", "- `a|b`", ListItemBlock.class),
                new Neighbor("Nummerierung", "1. A | B", ListItemBlock.class),
                new Neighbor("Aufgabe", "- [x] A | B", ListItemBlock.class),
                new Neighbor("Zitat", "> A | B", QuoteBlock.class),
                new Neighbor("Überschrift", "## A | B", HeadingBlock.class),
                new Neighbor("Codeblock", "```a|b\ntext\n```", CodeBlockBlock.class));
        return following.stream().flatMap(after -> Stream.of("\n", "\r\n", "\r")
                .map(ending -> Arguments.of(after, ending)));
    }

    @ParameterizedTest(name = "{index} Tabelle → {0} mit Pipe")
    @MethodSource("blocksWithPipes")
    void blockMarkersEndTheTableEvenWhenTheNextBlockContainsPipes(Neighbor after, String ending) {
        String source = lines("- Start", GRID, after.markdown()).replace("\n", ending);
        var blocks = parser.parse(source).getBlocks();
        assertEquals(3, blocks.size());
        assertInstanceOf(ListItemBlock.class, blocks.getFirst());
        assertEquals(3, assertInstanceOf(TableBlock.class, blocks.get(1)).getRows());
        assertInstanceOf(after.type(), blocks.getLast());
        String saved = writer.write(parser.parseInto(source));
        assertEquals(saved, writer.write(parser.parseInto(saved)));
        assertTrue(saved.contains("a|b") || saved.contains("A | B") || saved.contains("A \\| B"));
    }

    static Stream<Arguments> imports() {
        return Stream.of(',', ';', '\t').flatMap(separator -> Stream.of("\n", "\r\n", "\r")
                .flatMap(ending -> Stream.of("", "\ufeff").map(bom -> Arguments.of(separator, ending, bom))));
    }

    @ParameterizedTest(name = "{index} Import mit Trennzeichen {0}")
    @MethodSource("imports")
    void importBetweenListsPreservesLiteralCellsAndTrailingEmptyFields(char separator, String ending, String bom) {
        String data = bom + String.join(String.valueOf(separator), "Name", "Text", "Leer") + ending
                + String.join(String.valueOf(separator), "😀", "\"A|B\"", "") + ending
                + String.join(String.valueOf(separator), "Zwei", "\"a\"\"b\"", "");
        var table = DelimitedTables.parse(data, separator);
        var source = parser.parseInto("- Vorher\n\n1. Nachher");
        int start = source.getText().indexOf("Nachher");
        var changed = TableDocuments.insert(source, start, table);
        String expected = "- Vorher\n\n| Name | Text | Leer |\n| --- | --- | --- |\n"
                + "| 😀 | A\\|B |  |\n| Zwei | a\"b |  |\n\n1. Nachher";
        assertEquals(expected, writer.write(changed));
        var reopened = parser.parseInto(expected);
        var extracted = TableDocuments.at(reopened, reopened.getText().indexOf("Name")).orElseThrow().data();
        assertEquals(DelimitedTables.write(table, separator), DelimitedTables.write(extracted, separator));
    }

    private record Edit(String name, Function<TableData, List<TableData>> operation, String expected) {
        @Override public String toString() { return name; }
    }

    private static String lines(String... lines) { return String.join("\n", lines); }

    static Stream<Arguments> edits() {
        var edits = List.of(
                new Edit("Text aufsteigend", t -> List.of(t.sort(0, false, false)), lines(HEADER, ALPHA, BETA)),
                new Edit("Zahlen absteigend", t -> List.of(t.sort(1, true, true)), GRID),
                new Edit("Zahlen aufsteigend", t -> List.of(t.sort(1, true, false)), lines(HEADER, ALPHA, BETA)),
                new Edit("Zeile duplizieren", t -> List.of(t.duplicateRow(1)), lines(HEADER, BETA, BETA, ALPHA)),
                new Edit("Zeile verschieben", t -> List.of(t.moveRow(2, 1)), lines(HEADER, ALPHA, BETA)),
                new Edit("Spalte duplizieren", t -> List.of(t.duplicateColumn(2)),
                        lines("| **Name** | Menge | Notiz | Notiz |", "| --- | ---: | :---: | :---: |",
                                "| Beta | 10 | `x\\|y` | `x\\|y` |", "| Alpha | 2 |  |  |")),
                new Edit("Spalte verschieben", t -> List.of(t.moveColumn(1, 0)),
                        lines("| Menge | **Name** | Notiz |", "| ---: | --- | :---: |",
                                "| 10 | Beta | `x\\|y` |", "| 2 | Alpha |  |")),
                new Edit("Letzte Zelle füllen", t -> List.of(t.replaceCell(2, 2, "😀 A|B")),
                        lines(HEADER, BETA, "| Alpha | 2 | 😀 A\\|B |")),
                new Edit("Kopfzeile leeren", t -> List.of(t.replaceCell(0, 0, "")),
                        lines("|  | Menge | Notiz |", "| --- | ---: | :---: |", BETA, ALPHA)),
                new Edit("Bereich kopieren", t -> List.of(t.paste(2, 1, t.region(1, 1, 1, 2))),
                        lines(HEADER, BETA, "| Alpha | 10 | `x\\|y` |")),
                new Edit("Teilen", t -> t.split(2), lines(HEADER, BETA, "", HEADER, ALPHA)),
                new Edit("Zusammenführen", t -> List.of(t.join(t, true)), lines(HEADER, BETA, ALPHA, BETA, ALPHA)));
        return NEIGHBORS.stream().flatMap(neighbor -> edits.stream().map(edit -> Arguments.of(neighbor, edit)));
    }

    @ParameterizedTest(name = "{index} {0} mit {1}")
    @MethodSource("edits")
    void editsOnlyTheSelectedTable(Neighbor neighbor, Edit edit) {
        var source = parser.parseInto(surround(neighbor, GRID, neighbor));
        var table = TableDocuments.at(source, source.getText().indexOf("Name")).orElseThrow();
        var changed = TableDocuments.replace(source, table, edit.operation().apply(table.data()));
        String saved = writer.write(changed);
        assertEquals(surround(neighbor, edit.expected(), neighbor), saved);
        assertEquals(saved, writer.write(parser.parseInto(saved)));
        assertEquals(surround(neighbor, GRID, neighbor), writer.write(source));
    }
}
