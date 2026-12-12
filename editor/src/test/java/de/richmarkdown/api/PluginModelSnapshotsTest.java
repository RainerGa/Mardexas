/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.PluginModelExport;
import java.util.List;
import javafx.geometry.Insets;
import javafx.scene.text.FontPosture;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginModelSnapshotsTest {
    @Test void storedModelKeepsAllSupportedMetadataAndNeverResolvesImageReferences() {
        var style = TextDecoration.builder().presets().foreground("#12345678").background("transparent").fontFamily("Serif").fontSize(19.25)
                .fontPosture(FontPosture.ITALIC).fontWeight(FontWeight.THIN).strikethrough(true).underline(true).url("https://example.org").codeLanguage("java").build();
        var matrix = new TextAlignment[][]{{TextAlignment.CENTER}};
        var paragraph = ParagraphDecoration.builder().presets().spacing(3.5).alignment(TextAlignment.JUSTIFY).insets(new Insets(2, 4, 6, 8))
                .indentationLevel(3).graphicType(ParagraphDecoration.GraphicType.NUMBERED_LIST).startNumber(7).pageBreakBefore(true).pageBreakAfter(true)
                .tableDecoration(new TableDecoration(1, 1, matrix)).build();
        var image = new ImageDecoration("file:///nonexistent/literal-reference.png", 33, 44, "https://example.org/image");
        var header = HeaderFooter.builder().type(HeaderFooter.Type.HEADER).scope(HeaderFooter.Scope.FIRST_PAGE).content("日本語 😀 {page}").height(24).distanceFromEdge(12).build();
        var page = PageFormat.builder().pageSize(PageFormat.PageSize.LETTER).orientation(PageFormat.Orientation.LANDSCAPE).margins(new Insets(11, 22, 33, 44)).build();
        var source = new Document("A😀x", List.of(new DecorationModel(0, 3, style, paragraph), new DecorationModel(3, 1, image, null)), 3, page, List.of(header));
        var copy = PluginModelSnapshots.capture(source);
        assertEquals("A😀x", copy.rawText()); assertEquals(3, copy.caretPosition());
        assertEquals(new PluginModelExport.Text("#12345678", "transparent", "Serif", 19.25, "ITALIC", "THIN", true, true, "https://example.org", "java"), copy.runs().getFirst().text());
        assertEquals(new PluginModelExport.Image(image.getUrl(), 33, 44, image.getLink()), copy.runs().getLast().image());
        assertEquals(new PluginModelExport.Paragraph(3.5, "JUSTIFY", 2, 4, 6, 8, 3, "NUMBERED_LIST", 7, true, true,
                new PluginModelExport.Table(1, 1, List.of(List.of("CENTER")))), copy.runs().getFirst().paragraph());
        assertEquals(new PluginModelExport.Page("LETTER", "LANDSCAPE", 11, 22, 33, 44), copy.page());
        assertEquals(new PluginModelExport.HeaderFooter("HEADER", "FIRST_PAGE", "日本語 😀 {page}", 24, 12), copy.headersFooters().getFirst());
        style.setForeground("blue"); matrix[0][0] = TextAlignment.RIGHT; header.setContent("changed");
        assertEquals("#12345678", copy.runs().getFirst().text().foreground()); assertEquals("CENTER", copy.runs().getFirst().paragraph().table().cellAlignment().getFirst().getFirst());
        assertEquals("日本語 😀 {page}", copy.headersFooters().getFirst().content());
    }
    @Test void unsupportedDynamicFieldsAndOversizedMetadataFailInsteadOfLosingDataOrEvaluatingCode() {
        var field = new Field("never evaluate", Field.FieldType.VARIABLE) {
            @Override public String getValue() { throw new AssertionError("Export must not evaluate fields"); }
        };
        var decoration = new FieldDecoration(field);
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(new Document("x", List.of(new DecorationModel(0, 1, decoration, null)), 0)));
        var style = TextDecoration.builder().presets().url("x".repeat(65536)).build();
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(new Document("x", List.of(new DecorationModel(0, 1, style, null)), 0)));
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(new Document("x".repeat(65537))));
    }

    @Test void builtInFieldConfigurationsAreCopiedWithoutClockContextOrCustomImplementationCalls() {
        var variable = new Fields.VariableField("variable 日本語", "stored 😀");
        var title = new Fields.DocumentTitleField("title"); title.setTitle("Stored title");
        var author = new Fields.DocumentAuthorField("author"); author.setAuthor("Stored author");
        var subject = new Fields.DocumentSubjectField("subject"); subject.setSubject("Stored subject");
        var previousLocale = java.util.Locale.getDefault(java.util.Locale.Category.FORMAT);
        Fields.DateField localized; Fields.TimeField localizedTime; Fields.DateTimeField localizedDateTime;
        try {
            java.util.Locale.setDefault(java.util.Locale.Category.FORMAT, java.util.Locale.JAPAN);
            localized = new Fields.DateField("date", "yyyy-MM-dd 'literal'");
            localizedTime = new Fields.TimeField("time", "HH:mm");
            localizedDateTime = new Fields.DateTimeField("datetime", "uuuu-MM-dd HH:mm");
        } finally { java.util.Locale.setDefault(java.util.Locale.Category.FORMAT, previousLocale); }
        List<Field> fields = List.of(new Fields.PageNumberField("page"), new Fields.PageCountField("count"),
                localized, localizedTime, localizedDateTime, title, author, subject,
                new Fields.FileNameField(), new Fields.UserNameField(), variable);
        var runs = new java.util.ArrayList<DecorationModel>();
        for (int index = 0; index < fields.size(); index++) {
            var style = new FieldDecoration(fields.get(index)); style.setFontSize(19.25); style.setUnderline(true);
            runs.add(new DecorationModel(index, 1, style, null));
        }
        var source = new Document("x".repeat(fields.size()), runs, 0);
        var copy = PluginModelSnapshots.captureFields(source, 0);
        assertEquals(11, copy.fields().size());
        assertEquals("yyyy-MM-dd 'literal'", copy.fields().get(2).pattern());
        assertEquals("ja-JP", copy.fields().get(2).locale());
        assertEquals("ja-JP", copy.fields().get(3).locale());
        assertEquals("ja-JP", copy.fields().get(4).locale());
        assertEquals("HH:mm", copy.fields().get(3).pattern());
        assertEquals("uuuu-MM-dd HH:mm", copy.fields().get(4).pattern());
        assertEquals("Stored title", copy.fields().get(5).value());
        assertEquals("Stored author", copy.fields().get(6).value());
        assertEquals("Stored subject", copy.fields().get(7).value());
        assertNull(copy.fields().get(8).value()); assertNull(copy.fields().get(9).value());
        assertEquals("stored 😀", copy.fields().getLast().value());
        assertEquals("variable 日本語", copy.fields().getLast().name());
        variable.setValue("changed"); title.setTitle("changed");
        assertEquals("stored 😀", copy.fields().getLast().value()); assertEquals("Stored title", copy.fields().get(5).value());
        assertTrue(copy.model().runs().getFirst().text().underline()); assertEquals(19.25, copy.model().runs().getFirst().text().fontSize());
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(source));
        var custom = new Fields.VariableField("unknown") {
            @Override public String getName() { throw new AssertionError("Unknown field getter evaluated"); }
            @Override public String getValue() { throw new AssertionError("Unknown field evaluated"); }
        };
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.captureFields(new Document("x", List.of(
                new DecorationModel(0, 1, new FieldDecoration(custom), null)), 0), 0));
    }

    @Test void fieldIdentityAndLanguageSurviveStyleChangesPieceNormalizationAndUndo() {
        var first = new Fields.VariableField("first", "one"); var second = new Fields.VariableField("second", "two");
        var styled = TextDecoration.builder().fromDecoration(new FieldDecoration(first)).codeLanguage("java").underline(true).build();
        assertInstanceOf(FieldDecoration.class, styled);
        assertEquals("java", ((FieldDecoration) styled).copy().getCodeLanguage());
        var source = new Document("ab", List.of(new DecorationModel(0, 1, styled, null),
                new DecorationModel(1, 1, TextDecoration.builder().fromDecoration(new FieldDecoration(second)).codeLanguage("java").underline(true).build(), null)), 0);
        var pieces = new PieceTable(source);
        assertEquals(2, pieces.getDecorationModelList(0, 2).size(), "Different fields must not merge despite equal text styles");
        pieces.decorate(0, 2, TextDecoration.builder().fontWeight(FontWeight.BOLD).build());
        var changed = new Document(pieces.getText(), pieces.getDecorationModelList(0, 2), 0);
        var exported = PluginModelSnapshots.captureFields(changed, 0);
        assertEquals(List.of("first", "second"), exported.fields().stream().map(de.richmarkdown.plugins.PluginFieldModelExport.Field::name).toList());
        assertEquals("BOLD", exported.model().runs().getFirst().text().fontWeight());
        assertEquals("java", exported.model().runs().getFirst().text().codeLanguage());
        pieces.undo(); assertSame(first, ((FieldDecoration) pieces.getDecorationModelList(0, 2).getFirst().getDecoration()).getField());
        pieces.redo(); assertSame(second, ((FieldDecoration) pieces.getDecorationModelList(0, 2).getLast().getDecoration()).getField());
        var linked = PluginContentEdits.links(changed, new de.richmarkdown.plugins.DocumentLinks("doc", 1,
                List.of(new de.richmarkdown.plugins.DocumentLinks.Span(0, 1, "https://example.org"))));
        assertSame(first, ((FieldDecoration) linked.getDecorations().getFirst().getDecoration()).getField());
        assertEquals("https://example.org", ((FieldDecoration) linked.getDecorations().getFirst().getDecoration()).getURL());
        var formatted = EditorPluginSession.formatted(changed, new de.richmarkdown.plugins.DocumentFormatting("doc", 1,
                List.of(new de.richmarkdown.plugins.DocumentFormatting.Span(0, 2, false, true, null, null))));
        assertSame(first, ((FieldDecoration) formatted.getDecorations().getFirst().getDecoration()).getField());
        assertEquals(FontPosture.ITALIC, ((FieldDecoration) formatted.getDecorations().getFirst().getDecoration()).getFontPosture());
    }

    @Test void aggregateTableCopiesAreBoundedBeforeTraversingEveryRepeatedMatrix() {
        var paragraph = ParagraphDecoration.builder().presets().tableDecoration(new TableDecoration(64, 64)).build();
        var style = TextDecoration.builder().presets().build();
        assertThrows(IllegalArgumentException.class, () -> PluginModelSnapshots.capture(new Document("ab", List.of(
                new DecorationModel(0, 1, style, paragraph), new DecorationModel(1, 1, style, paragraph)), 0)));
    }
}
