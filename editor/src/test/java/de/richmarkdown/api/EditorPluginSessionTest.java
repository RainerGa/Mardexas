/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.TextEdit;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginSessionTest {
    @Test void preservesUneditedStylesAndSettings() {
        var decoration = TextDecoration.builder().presets().fontWeight(javafx.scene.text.FontWeight.BOLD).build();
        var paragraph = ParagraphDecoration.builder().presets().build();
        var original = new Document("Hello world", List.of(new DecorationModel(0, 11, decoration, paragraph)), 0);
        var edit = new DocumentEdit("doc", 1, List.of(new TextEdit(6, 11, "Mardexas")));
        var result = EditorPluginSession.replacement(original, edit);
        assertEquals("Hello Mardexas", result.getText());
        assertEquals(decoration, result.getDecorations().getFirst().getDecoration());
        assertEquals(original.getPageFormat(), result.getPageFormat());
        assertEquals(original.getHeadersFooters(), result.getHeadersFooters());
        assertEquals("Hello world", original.getText());
    }

    @Test void formattingRetainsOtherAttributesAndAtomicObjects() {
        var text = TextDecoration.builder().presets().fontPosture(javafx.scene.text.FontPosture.ITALIC).build();
        var paragraph = ParagraphDecoration.builder().presets().build();
        var image = new ImageDecoration("file:/image.png");
        var original = new Document("Hello image", List.of(new DecorationModel(0, 6, text, paragraph),
                new DecorationModel(6, 5, image, paragraph)), 3);
        var formatting = new de.richmarkdown.plugins.DocumentFormatting("doc", 1, List.of(
                new de.richmarkdown.plugins.DocumentFormatting.Span(0, 11, true, null, null, null)));
        var result = EditorPluginSession.formatted(original, formatting);
        assertEquals(original.getText(), result.getText());
        var style = (TextDecoration) result.getDecorations().getFirst().getDecoration();
        assertEquals(javafx.scene.text.FontWeight.BOLD, style.getFontWeight());
        assertEquals(javafx.scene.text.FontPosture.ITALIC, style.getFontPosture());
        assertEquals(image, result.getDecorations().getLast().getDecoration());
        assertEquals(original.getPageFormat(), result.getPageFormat());
        assertEquals(original.getHeadersFooters(), result.getHeadersFooters());
        assertThrows(IllegalArgumentException.class, () -> EditorPluginSession.formatted(original,
                new de.richmarkdown.plugins.DocumentFormatting("doc", 1, List.of(
                        new de.richmarkdown.plugins.DocumentFormatting.Span(7, 9, true, null, null, null)))));
    }

    @Test void rejectsPartialImageEdits() {
        var image = new ImageDecoration("file:/image.png");
        var original = new Document("image", List.of(new DecorationModel(0, 5, image,
                ParagraphDecoration.builder().presets().build())), 0);
        var edit = new DocumentEdit("doc", 1, List.of(new TextEdit(1, 3, "x")));
        assertThrows(IllegalArgumentException.class, () -> EditorPluginSession.replacement(original, edit));
    }

    @Test void extendedFormattingPreservesHyperlinksParagraphsAndOtherTextAttributes() {
        var decoration = TextDecoration.builder().presets().url("https://example.org/")
                .fontPosture(javafx.scene.text.FontPosture.ITALIC).underline(true).build();
        var paragraph = ParagraphDecoration.builder().presets().build();
        var original = new Document("Hello world", List.of(new DecorationModel(0, 11, decoration, paragraph)), 3);
        var style = new de.richmarkdown.plugins.DocumentFormatting.Style("Noto Sans", 24.0,
                de.richmarkdown.plugins.DocumentFormatting.Weight.MEDIUM, "#123456", "#abcdef80", "java");
        var result = EditorPluginSession.formatted(original, new de.richmarkdown.plugins.DocumentFormatting("doc", 1,
                List.of(new de.richmarkdown.plugins.DocumentFormatting.Span(0, 5, null, null, null, true, style))));
        var changed = (TextDecoration) result.getDecorations().getFirst().getDecoration();
        assertEquals("Noto Sans", changed.getFontFamily());
        assertEquals(24.0, changed.getFontSize());
        assertEquals(javafx.scene.text.FontWeight.MEDIUM, changed.getFontWeight());
        assertEquals("#123456", changed.getForeground());
        assertEquals("#abcdef80", changed.getBackground());
        assertEquals("java", changed.getCodeLanguage());
        assertTrue(changed.isStrikethrough());
        assertTrue(changed.isUnderline());
        assertEquals(decoration.getURL(), changed.getURL());
        assertEquals(decoration.getFontPosture(), changed.getFontPosture());
        assertEquals(paragraph, result.getDecorations().getFirst().getParagraphDecoration());
        assertEquals(decoration, result.getDecorations().getLast().getDecoration());
        assertEquals(original.getText(), result.getText());
    }
}
