/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentParagraphFormatting;
import java.util.List;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginParagraphEditsTest {
    private static final DocumentParagraphFormatting.Style HEADING = new DocumentParagraphFormatting.Style(
            2, null, null, null, null, null, null, null, null);
    private static DocumentParagraphFormatting request(int start, int end, DocumentParagraphFormatting.Style style) {
        return new DocumentParagraphFormatting("doc", 1, List.of(new DocumentParagraphFormatting.Span(start, end, style)));
    }

    @Test void splitsRunsAndRetainsInlineStylesUnselectedParagraphsAndDocumentProperties() {
        var text = TextDecoration.builder().presets().fontPosture(FontPosture.ITALIC).url("https://example.org/")
                .foreground("#123456").underline(true).build();
        var paragraph = ParagraphDecoration.builder().presets().spacing(6).pageBreakAfter(true).build();
        var source = new Document("one\ntwo\nthree", List.of(new DecorationModel(0, 13, text, paragraph)), 6);
        var result = PluginParagraphEdits.apply(source, request(4, 8, HEADING));
        assertEquals(source.getText(), result.getText()); assertEquals(source.getCaretPosition(), result.getCaretPosition());
        assertEquals(source.getPageFormat(), result.getPageFormat()); assertEquals(source.getHeadersFooters(), result.getHeadersFooters());
        assertEquals(3, result.getDecorations().size());
        assertEquals(text, result.getDecorations().getFirst().getDecoration());
        assertEquals(text, result.getDecorations().getLast().getDecoration());
        var selected = result.getDecorations().get(1);
        assertEquals(4, selected.getStart()); assertEquals(4, selected.getLength());
        assertEquals(paragraph, selected.getParagraphDecoration());
        var changed = (TextDecoration) selected.getDecoration();
        assertEquals(24.0, changed.getFontSize()); assertEquals(FontWeight.BOLD, changed.getFontWeight());
        assertEquals(text.getFontPosture(), changed.getFontPosture()); assertEquals(text.getURL(), changed.getURL());
        assertEquals(text.getForeground(), changed.getForeground()); assertTrue(changed.isUnderline());
    }

    @Test void appliesBoundedListLayoutAndExplicitClearing() {
        var source = new Document("one\ntwo");
        var style = new DocumentParagraphFormatting.Style(null, DocumentParagraphFormatting.Alignment.JUSTIFY,
                DocumentParagraphFormatting.ListStyle.NUMBERED, 3, 7, 8.0,
                new DocumentParagraphFormatting.Insets(1, 2, 3, 4), true, true);
        var listed = PluginParagraphEdits.apply(source, request(0, 7, style));
        var paragraph = listed.getDecorations().getFirst().getParagraphDecoration();
        assertEquals(ParagraphDecoration.GraphicType.NUMBERED_LIST, paragraph.getGraphicType());
        assertEquals(3, paragraph.getIndentationLevel()); assertEquals(7, paragraph.getStartNumber());
        assertEquals(8.0, paragraph.getSpacing()); assertEquals(TextAlignment.JUSTIFY, paragraph.getAlignment());
        assertEquals(1.0, paragraph.getTopInset()); assertEquals(2.0, paragraph.getRightInset());
        assertEquals(3.0, paragraph.getBottomInset()); assertEquals(4.0, paragraph.getLeftInset());
        assertTrue(paragraph.isPageBreakBefore()); assertTrue(paragraph.isPageBreakAfter());
        var cleared = PluginParagraphEdits.apply(listed, request(0, 7, new DocumentParagraphFormatting.Style(
                0, null, DocumentParagraphFormatting.ListStyle.NONE, null, null, null, null, false, null)));
        var plain = cleared.getDecorations().getFirst().getParagraphDecoration();
        assertEquals(0, plain.getIndentationLevel()); assertEquals(ParagraphDecoration.GraphicType.NONE, plain.getGraphicType());
        assertFalse(plain.isPageBreakBefore()); assertTrue(plain.isPageBreakAfter()); assertEquals(paragraph.getLeftInset(), plain.getLeftInset());
        assertEquals(14.0, ((TextDecoration) cleared.getDecorations().getFirst().getDecoration()).getFontSize());
    }

    @Test void preservesAtomicObjectsAndRejectsTableParagraphsWithoutChangingSource() {
        var paragraph = ParagraphDecoration.builder().presets().build();
        var image = new ImageDecoration("file:/image.png");
        var source = new Document("image\nplain", List.of(new DecorationModel(0, 5, image, paragraph),
                new DecorationModel(5, 6, TextDecoration.builder().presets().build(), paragraph)), 0);
        var result = PluginParagraphEdits.apply(source, request(0, 6, HEADING));
        assertEquals(image, result.getDecorations().getFirst().getDecoration());
        var table = new Document("cell", List.of(new DecorationModel(0, 4, TextDecoration.builder().presets().build(),
                ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(1, 1)).build())), 0);
        assertThrows(IllegalArgumentException.class, () -> PluginParagraphEdits.apply(table, request(0, 4, HEADING)));
        assertTrue(table.getDecorations().getFirst().getParagraphDecoration().hasTableDecoration());
    }

    @Test void handlesEmptyAndTrailingEmptyParagraphsWithoutBorrowingPreviousChanges() {
        var empty = PluginParagraphEdits.apply(new Document(""), request(0, 0, HEADING));
        assertEquals("", empty.getText()); assertEquals(0, empty.getDecorations().getFirst().getLength());
        assertEquals(24.0, ((TextDecoration) empty.getDecorations().getFirst().getDecoration()).getFontSize());
        var source = new Document("one\n");
        var result = PluginParagraphEdits.apply(source, new DocumentParagraphFormatting("doc", 1, List.of(
                new DocumentParagraphFormatting.Span(0, 4, HEADING), new DocumentParagraphFormatting.Span(4, 4,
                        new DocumentParagraphFormatting.Style(null, DocumentParagraphFormatting.Alignment.CENTER, null, null, null, null, null, null, null)))));
        assertEquals(14.0, ((TextDecoration) result.getDecorations().getLast().getDecoration()).getFontSize());
        assertEquals(TextAlignment.CENTER, result.getDecorations().getLast().getParagraphDecoration().getAlignment());
    }

    @Test void textModelRoundTripsExplicitEmptyTailWithEmojiOffsetsAndTypingStyle() {
        var source = new Document("a😀\n");
        var changed = PluginParagraphEdits.apply(source, request(source.getText().length(), source.getText().length(), HEADING));
        var buffer = new PieceTable(changed);
        var exported = buffer.getDecorationModelList(0, buffer.getTextLength());
        assertEquals(2, exported.size());
        assertEquals(source.getText().length(), exported.getLast().getStart());
        assertEquals(0, exported.getLast().getLength());
        assertEquals(24.0, ((TextDecoration) exported.getLast().getDecoration()).getFontSize());
        assertEquals(24.0, ((TextDecoration) buffer.getDecorationAtCaret(buffer.getTextLength())).getFontSize());
        var reopened = new PieceTable(new Document(buffer.getText(), exported, 0));
        assertEquals(exported, reopened.getDecorationModelList(0, reopened.getTextLength()));
    }
}
