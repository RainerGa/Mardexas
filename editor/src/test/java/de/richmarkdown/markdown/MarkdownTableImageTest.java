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

package de.richmarkdown.markdown;

import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TableDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TDD Phase 6: Tabellen (GFM) und Bilder – Writer, Parser, Round-Trip
 * (PROJEKTPLAN 5.3, 7.1).
 */
class MarkdownTableImageTest {

    private final MarkdownWriter writer = new MarkdownWriter();
    private final MarkdownParser parser = new MarkdownParser();

    @TempDir
    Path tempDir;

    private static final String SEP = "\u200b";
    private static final String IMAGE_PLACEHOLDER = "\ufeff";

    // ---------- Helfer ----------

    private Document doc(String text, DecorationModel... models) {
        return new Document(text, java.util.List.of(models), 0);
    }

    private DecorationModel dm(int start, int length, com.gluonhq.richtextarea.model.Decoration td,
                               ParagraphDecoration pd) {
        return new DecorationModel(start, length, td, pd);
    }

    private TextDecoration normal() {
        return TextDecoration.builder().presets().build();
    }

    private ParagraphDecoration paragraph() {
        return ParagraphDecoration.builder().presets().build();
    }

    private ParagraphDecoration tableDecoration(int rows, int columns) {
        return ParagraphDecoration.builder().presets()
                .tableDecoration(new TableDecoration(rows, columns))
                .build();
    }

    // ---------- Writer: Tabellen ----------

    @Test
    void writesGfmTable() {
        Document document = doc("a" + SEP + "b" + SEP + "c" + SEP + "d",
                dm(0, 7, normal(), tableDecoration(2, 2)));
        assertEquals("| a | b |\n| --- | --- |\n| c | d |", writer.write(document));
    }

    @Test
    void writesSingleRowTable() {
        Document document = doc("h1" + SEP + "h2",
                dm(0, 5, normal(), tableDecoration(1, 2)));
        assertEquals("| h1 | h2 |\n| --- | --- |", writer.write(document));
    }

    @Test
    void writesTableWithEmptyCells() {
        Document document = doc("a" + SEP + SEP + "c" + SEP + "d",
                dm(0, 6, normal(), tableDecoration(2, 2)));
        assertEquals("| a |  |\n| --- | --- |\n| c | d |", writer.write(document));
    }

    @Test
    void writesTableWithFormattedCells() {
        // Visible formatting is represented by decorations, not Markdown characters in plain text.
        ParagraphDecoration table = tableDecoration(2, 2);
        Document document = doc("a" + SEP + "b" + SEP + "c" + SEP + "d",
                dm(0, 1, TextDecoration.builder().presets().fontWeight(javafx.scene.text.FontWeight.BOLD).build(), table),
                dm(1, 6, normal(), table));
        assertEquals("| **a** | b |\n| --- | --- |\n| c | d |", writer.write(document));
        assertEquals("a" + SEP + "b" + SEP + "c" + SEP + "d", parser.parseInto(writer.write(document)).getText());
    }

    @Test
    void unformattedMarkdownCharactersInTableCellsRemainLiteral() {
        Document document = doc("**a**" + SEP + "b" + SEP + "c" + SEP + "d",
                dm(0, 11, normal(), tableDecoration(2, 2)));
        assertEquals("| \\*\\*a\\*\\* | b |\n| --- | --- |\n| c | d |", writer.write(document));
        assertEquals(document.getText(), parser.parseInto(writer.write(document)).getText());
    }

    @Test
    void tableIsSeparatedFromOtherBlocks() {
        Document document = doc("text\n\n" + "a" + SEP + "b",
                dm(0, 5, normal(), paragraph()),
                dm(5, 1, normal(), paragraph()),
                dm(6, 3, normal(), tableDecoration(1, 2)));
        assertEquals("text\n\n| a | b |\n| --- | --- |", writer.write(document));
    }

    @Test
    void tableWithTrailingEmptyParagraphIsWrittenOnce() {
        // So stellt die Bibliothek eine native Tabelle dar: EIN Absatz mit
        // Zellseparatoren, gefolgt von einem leeren Absatz (Ende des
        // Dokuments). Der leere Folgeabsatz darf nicht über den
        // Decoration-Fallback zu einer zweiten Tabelle werden.
        Document document = doc("a" + SEP + "b" + SEP + "c" + SEP + "d" + "\n",
                dm(0, 8, normal(), tableDecoration(2, 2)));
        assertEquals("| a | b |\n| --- | --- |\n| c | d |\n", writer.write(document));
    }

    @Test
    void tableWithEmptyTrailingParagraphAfterTextIsWrittenOnce() {
        Document document = doc("before\n" + SEP + SEP + SEP + "\n",
                dm(0, 6, normal(), paragraph()),
                dm(7, 4, normal(), tableDecoration(2, 2)));
        assertEquals("before\n\n|  |  |\n| --- | --- |\n|  |  |\n", writer.write(document));
    }

    // ---------- Writer: Bilder ----------

    @Test
    void writesImage() {
        Document document = doc(IMAGE_PLACEHOLDER,
                dm(0, 1, new ImageDecoration("https://example.com/img.png"), paragraph()));
        assertEquals("![](https://example.com/img.png)", writer.write(document));
    }

    @Test
    void writesImageWithLocalPath() {
        Document document = doc(IMAGE_PLACEHOLDER,
                dm(0, 1, new ImageDecoration("images/pic.png"), paragraph()));
        assertEquals("![](images/pic.png)", writer.write(document));
    }

    @Test
    void imageIsSeparatedFromOtherBlocks() {
        Document document = doc("text\n\n" + IMAGE_PLACEHOLDER,
                dm(0, 5, normal(), paragraph()),
                dm(5, 1, normal(), paragraph()),
                dm(6, 1, new ImageDecoration("img.png"), paragraph()));
        assertEquals("text\n\n![](img.png)", writer.write(document));
    }

    // ---------- Parser: Tabellen ----------

    @Test
    void parsesGfmTable() {
        MarkdownModel model = parser.parse("| a | b |\n| --- | --- |\n| 1 | 2 |");
        assertEquals(1, model.getBlocks().size());
        assertTrue(model.getBlocks().get(0) instanceof TableBlock);
        TableBlock table = (TableBlock) model.getBlocks().get(0);
        assertEquals(2, table.getRows());
        assertEquals(2, table.getColumns());
        assertEquals("a", table.getCellText(0, 0));
        assertEquals("b", table.getCellText(0, 1));
        assertEquals("1", table.getCellText(1, 0));
        assertEquals("2", table.getCellText(1, 1));
    }

    @Test
    void parsesTableWithoutLeadingPipes() {
        MarkdownModel model = parser.parse("a | b\n--- | ---\n1 | 2");
        assertTrue(model.getBlocks().get(0) instanceof TableBlock);
        assertEquals("a", ((TableBlock) model.getBlocks().get(0)).getCellText(0, 0));
    }

    @Test
    void parsesTableWithAlignment() {
        MarkdownModel model = parser.parse("| a | b |\n| :--- | ---: |\n| 1 | 2 |");
        TableBlock table = (TableBlock) model.getBlocks().get(0);
        assertEquals("a", table.getCellText(0, 0));
        assertEquals(2, table.getColumns());
    }

    @Test
    void parsesTableWithFormattedCells() {
        MarkdownModel model = parser.parse("| **a** | b |\n| --- | --- |\n| 1 | 2 |");
        TableBlock table = (TableBlock) model.getBlocks().get(0);
        // Zellinhalt wird als Inline-Läufe geparst (Formatierung erhalten)
        assertEquals("a", table.getCellText(0, 0));
        assertTrue(table.getCell(0, 0).get(0).isBold());
        assertFalse(table.getCell(0, 1).get(0).isBold());
    }

    @Test
    void parseInto_createsTableDecoration() {
        Document document = parser.parseInto("| a | b |\n| --- | --- |\n| 1 | 2 |");
        ParagraphDecoration pd = document.getDecorations().get(0).getParagraphDecoration();
        assertNotNull(pd.getTableDecoration());
        assertEquals(2, pd.getTableDecoration().getRows());
        assertEquals(2, pd.getTableDecoration().getColumns());
    }

    @Test
    void parseInto_tableTextContainsSeparators() {
        Document document = parser.parseInto("| a | b |\n| --- | --- |\n| 1 | 2 |");
        assertTrue(document.getText().contains(SEP), "table text must contain separators: " + document);
    }

    // ---------- Parser: Bilder ----------

    @Test
    void parsesImage() {
        MarkdownModel model = parser.parse("![alt](https://example.com/img.png)");
        assertTrue(model.getBlocks().get(0) instanceof ImageBlock);
        ImageBlock image = (ImageBlock) model.getBlocks().get(0);
        assertEquals("https://example.com/img.png", image.getUrl());
    }

    @Test
    void parsesImageWithLocalPath() {
        MarkdownModel model = parser.parse("![](images/pic.png)");
        assertEquals("images/pic.png", ((ImageBlock) model.getBlocks().get(0)).getUrl());
    }

    @Test
    void parsesHtmlLinkedImageAndItsSize() {
        String html = "<a href=\"https://example.com\"><img src=\"logo.svg\" "
                + "height=\"100px\" width=\"100px\"></a>";
        ImageBlock image = (ImageBlock) parser.parse(html).getBlocks().get(0);
        assertEquals("logo.svg", image.getUrl());
        assertEquals("https://example.com", image.getLink());
        assertEquals(100, image.getWidth());
        assertEquals(100, image.getHeight());
    }

    @Test
    void parsesStandaloneHtmlImageAndItsSize() {
        ImageBlock image = (ImageBlock) parser.parse(
                "<img src=\"/.github/images/partdesign.jpg\" width=\"800\"/>")
                .getBlocks().get(0);

        assertEquals("/.github/images/partdesign.jpg", image.getUrl());
        assertEquals(800, image.getWidth());
        assertEquals(-1, image.getHeight());
        assertEquals(null, image.getLink());
    }

    @Test
    void parseInto_resolvesHtmlImageRelativeToMarkdownDirectory() throws IOException {
        Path imagePath = tempDir.resolve("src/Gui/Icons/freecad.svg");
        Files.createDirectories(imagePath.getParent());
        Files.writeString(imagePath, "<svg xmlns=\"http://www.w3.org/2000/svg\"/>");
        String html = "<a href=\"https://freecad.org\"><img "
                + "src=\"/src/Gui/Icons/freecad.svg\"></a>";

        Document document = parser.parseInto(html, tempDir);
        ImageDecoration decoration = document.getDecorations().stream()
                .map(DecorationModel::getDecoration)
                .filter(ImageDecoration.class::isInstance)
                .map(ImageDecoration.class::cast)
                .findFirst()
                .orElseThrow();

        assertEquals(imagePath.toUri().toString(), decoration.getUrl());
        assertEquals("<a href=\"https://freecad.org\"><img "
                + "src=\"src/Gui/Icons/freecad.svg\"></a>",
                writer.write(document, tempDir));
    }

    @Test
    void parseInto_missingLocalImageShowsPlaceholderAndPreservesMarkup() {
        String html = "<a href=\"https://freecad.org\"><img "
                + "src=\"/src/Gui/Icons/freecad.svg\"></a>";

        Document document = parser.parseInto(html, tempDir);

        assertTrue(document.getText().contains("[Bild nicht gefunden: /src/Gui/Icons/freecad.svg]"));
        assertFalse(document.getDecorations().stream()
                .anyMatch(model -> model.getDecoration() instanceof ImageDecoration));
        assertEquals("<a href=\"https://freecad.org\"><img "
                + "src=\"/src/Gui/Icons/freecad.svg\"></a>",
                writer.write(document, tempDir));
    }

    @Test
    void parseInto_missingStandaloneHtmlImageShowsPlaceholderAndPreservesMarkup() {
        String html = "<img src=\"/.github/images/partdesign.jpg\" width=\"800\"/>";

        Document document = parser.parseInto(html, tempDir);

        assertTrue(document.getText().contains(
                "[Bild nicht gefunden: /.github/images/partdesign.jpg]"));
        assertEquals("<img src=\"/.github/images/partdesign.jpg\" width=\"800px\">",
                writer.write(document, tempDir));
    }

    @Test
    void editedMissingImagePlaceholderIsSavedAsText() {
        ImagePlaceholder placeholder = new ImagePlaceholder("missing.png", null, -1, -1);
        MarkdownModel model = MarkdownModel.of(new ParagraphBlock(List.of(
                Inline.builder("Edited missing image").url(placeholder.marker()).build())));

        assertEquals("Edited missing image", writer.write(model));
    }

    @Test
    void parseInto_createsImageDecoration() {
        Document document = parser.parseInto("![alt](img.png)");
        boolean found = document.getDecorations().stream()
                .anyMatch(dm -> dm.getDecoration() instanceof ImageDecoration);
        assertTrue(found, "image decoration expected in " + document);
    }

    @Test
    void parseInto_imageTextContainsPlaceholder() {
        Document document = parser.parseInto("![alt](img.png)");
        assertTrue(document.getText().contains(IMAGE_PLACEHOLDER),
                "image placeholder expected in " + document);
    }

    // ---------- Round-Trip ----------

    @Test
    void roundTrip_table() {
        assertRoundTrip("| a | b |\n| --- | --- |\n| 1 | 2 |");
    }

    @Test
    void roundTrip_tableWithEmptyCells() {
        assertRoundTrip("| a |  |\n| --- | --- |\n| c | d |");
    }

    @Test
    void roundTrip_tableWithFormattedCells() {
        assertRoundTrip("| **a** | b |\n| --- | --- |\n| 1 | 2 |");
    }

    @Test
    void escapedPipesAreLiteralInFormattedAndCodeCells() {
        String markdown = "| **A\\|B** | `x\\|y` |\n| --- | ---: |\n| a\\\\\\|b | c\\| |";
        Document document = parser.parseInto(markdown);
        assertEquals(String.join(SEP, "A|B", "x|y", "a\\|b", "c|"), document.getText());
        assertEquals(markdown, writer.write(document));
        assertEquals(document.getText(), parser.parseInto(writer.write(document)).getText());
    }

    @Test
    void evenBackslashRunEndsAtColumnBoundaryAndFinalEscapedPipeIsData() {
        Document document = parser.parseInto("a\\\\|b\\|\n---|---");
        assertEquals("a\\" + SEP + "b|", document.getText());
        assertEquals("| a\\\\ | b\\| |\n| --- | --- |", writer.write(document));
    }

    @Test
    void literalBackslashesBeforePipesSurviveCodeAndLinkRoundTrips() {
        for (int count = 1; count <= 3; count++) {
            String content = "x\\z" + "\\".repeat(count) + "|y";
            String target = "https://example.com/" + content;
            var table = tableDecoration(1, 2);
            Document document = doc(content + SEP + "link",
                    dm(0, content.length(), TextDecoration.builder().presets()
                            .fontFamily(MarkdownStyles.MONOSPACED).build(), table),
                    dm(content.length(), 1, normal(), table),
                    dm(content.length() + 1, 4, TextDecoration.builder().presets().url(target).build(), table));
            String markdown = writer.write(document);
            TableBlock parsed = (TableBlock) parser.parse(markdown).getBlocks().getFirst();
            assertEquals(2, parsed.getColumns());
            assertEquals(content, parsed.getCellText(0, 0));
            assertTrue(parsed.getCell(0, 0).getFirst().isCode());
            assertEquals(target, parsed.getCell(0, 1).getFirst().getUrl());
            assertRoundTrip(markdown);
        }
        assertRoundTrip("`x\\|y` [link](https://example.com/x\\|y)");
    }

    @Test
    void escapedPipeAloneDoesNotStartOrContinueATable() {
        assertFalse(parser.parse("a\\|b\n---|---").getBlocks().getFirst() instanceof TableBlock);
        var blocks = parser.parse("| a | b |\n| --- | --- |\na\\|b").getBlocks();
        assertEquals(2, blocks.size());
        assertEquals(1, ((TableBlock) blocks.getFirst()).getRows());
        assertTrue(blocks.getLast() instanceof ParagraphBlock);
    }

    @Test
    void zeroWidthSpaceInCellCannotInjectAnotherColumn() {
        Document document = parser.parseInto("| a\u200bb | c |\n| --- | --- |");
        assertEquals("ab" + SEP + "c", document.getText());
        assertEquals("| ab | c |\n| --- | --- |", writer.write(document));
    }

    @Test
    void emptySingleCellKeepsItsOwnDecorationAtDocumentEnd() {
        assertRoundTrip("|  |\n| --- |");
        assertRoundTrip("Vorher\n\n|  |\n| ---: |");
        assertRoundTrip("|  |\n| --- |\n\nNachher");
    }

    @Test
    void raggedRowsPreserveEmptyCellsAlignmentAndInlineContentOnReopening() {
        String source = "**Vorher**\n\n| Name | Wert | Link |\n| :---: | ---: | --- |\n"
                + "| 😀 | `x\\|y` | [A\\|B](https://example.org) |\n| Leer |\n\n*Nachher*";
        String expected = source.replace("| Leer |", "| Leer |  |  |");
        Document document = parser.parseInto(source);
        assertEquals(expected, writer.write(document));
        Document reopened = parser.parseInto(writer.write(document));
        assertEquals(document.getText(), reopened.getText());
        assertEquals(expected, writer.write(reopened));
        var blocks = parser.parse(expected).getBlocks();
        var table = blocks.stream().filter(TableBlock.class::isInstance)
                .map(TableBlock.class::cast).findFirst().orElseThrow();
        assertEquals(3, table.getRows());
        assertEquals(3, table.getColumns());
        assertEquals(javafx.scene.text.TextAlignment.CENTER, table.getColumnAlignment(0));
        assertEquals(javafx.scene.text.TextAlignment.RIGHT, table.getColumnAlignment(1));
        assertEquals("😀", table.getCellText(1, 0));
        assertEquals("x|y", table.getCellText(1, 1));
        assertTrue(table.getCell(1, 1).getFirst().isCode());
        assertEquals("A|B", table.getCellText(1, 2));
        assertEquals("https://example.org", table.getCell(1, 2).getFirst().getUrl());
        assertEquals("", table.getCellText(2, 1));
        assertEquals("", table.getCellText(2, 2));
    }

    @Test
    void tableBlockRequiresOneCellPerPositionAndOneAlignmentPerColumn() {
        var cells = List.of(List.of(Inline.text("A")), List.of(Inline.text("B")));
        assertThrows(IllegalArgumentException.class, () -> new TableBlock(2, 2, cells));
        assertThrows(IllegalArgumentException.class, () -> new TableBlock(1, 1, null));
        assertThrows(IllegalArgumentException.class, () -> new TableBlock(1, 2, cells, List.of()));
        var table = new TableBlock(1, 2, cells);
        assertEquals(cells, table.getCells());
        assertThrows(UnsupportedOperationException.class, () -> table.getCells().clear());
    }

    @Test
    void roundTrip_image() {
        assertRoundTrip("![](https://example.com/img.png)");
    }

    @Test
    void roundTrip_imageWithLocalPath() {
        assertRoundTrip("![](images/pic.png)");
    }

    @Test
    void roundTrip_htmlLinkedImage() {
        String html = "<a href=\"https://example.com\"><img src=\"logo.svg\" "
                + "height=\"100px\" width=\"100px\"></a>";
        assertEquals("<a href=\"https://example.com\"><img src=\"logo.svg\" "
                        + "width=\"100px\" height=\"100px\"></a>",
                writer.write(parser.parseInto(html)));
    }

    @Test
    void roundTrip_tableAmongOtherBlocks() {
        assertRoundTrip("text\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\nmore text");
    }

    @Test
    void roundTrip_imageAmongOtherBlocks() {
        assertRoundTrip("text\n\n![](img.png)\n\nmore text");
    }

    @Test
    void roundTrip_documentWithTableAndImage() {
        assertRoundTrip("# Title\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\n![](img.png)\n\n- x\n- y");
    }

    // ---------- Helfer ----------

    private void assertRoundTrip(String markdown) {
        Document document = parser.parseInto(markdown);
        String written = writer.write(document);
        assertEquals(markdown, written, "round trip failed");
    }

    @Test void comparisonResolvesImagesWithoutChangingTheEditorSnapshot() throws IOException {
        var path = Files.writeString(tempDir.resolve("local.svg"), "<svg/>");
        var original = parser.parseInto("![a](local.svg)\n\n![b](missing.png)\n\n![c](//example.org/icon.png)");
        var normalized = parser.normalizeComparisonImages(original, tempDir);
        assertEquals(List.of(path.toUri().toString(), "https://example.org/icon.png"),
                normalized.getDecorations().stream().map(DecorationModel::getDecoration)
                        .filter(ImageDecoration.class::isInstance).map(ImageDecoration.class::cast)
                        .map(ImageDecoration::getUrl).toList());
        assertTrue(normalized.getText().contains(tempDir.resolve("missing.png").toUri().toString()));
        assertEquals(3, original.getDecorations().stream()
                .filter(run -> run.getDecoration() instanceof ImageDecoration).count());
        assertEquals(normalized.getText(), parser.normalizeComparisonImages(normalized, tempDir).getText());
        var missing = parser.parseInto("![a](missing.png)", tempDir);
        assertTrue(parser.normalizeComparisonImages(missing, tempDir).getText()
                .contains(tempDir.resolve("missing.png").toUri().toString()));
    }

    @Test void malformedImageDimensionsAreIgnoredWithoutDiscardingTheImage() {
        var image = (ImageBlock) parser.parse("<img src=\"icon.png\" width=\"auto\" height=\"99999999999px\">")
                .getBlocks().getFirst();
        assertEquals(-1, image.getWidth());
        assertEquals(-1, image.getHeight());
        assertEquals("icon.png", image.getUrl());
    }
}
