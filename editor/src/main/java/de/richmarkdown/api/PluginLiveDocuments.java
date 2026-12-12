/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentModelV2;
import de.richmarkdown.plugins.PluginModelExport;
import java.util.*;
import javafx.geometry.Insets;
import javafx.scene.text.*;

/** Pure native-model conversion. Never resolves a resource or evaluates plugin code. */
final class PluginLiveDocuments {
    private PluginLiveDocuments() { }
    static PageFormat page(DocumentModelV2.Layout layout) {
        var p = layout.page();
        return PageFormat.builder().pageSize(PageFormat.PageSize.valueOf(p.size())).orientation(PageFormat.Orientation.valueOf(p.orientation()))
                .margins(new Insets(p.top(), p.right(), p.bottom(), p.left())).build();
    }
    static List<HeaderFooter> headers(DocumentModelV2.Layout layout) {
        return layout.headersFooters().stream().map(h -> HeaderFooter.builder().type(HeaderFooter.Type.valueOf(h.type()))
                .scope(HeaderFooter.Scope.valueOf(h.scope())).content(h.content()).height(h.height()).distanceFromEdge(h.distanceFromEdge()).build()).toList();
    }
    static DocumentAttributes attributes(Map<String,String> metadata, List<DocumentModelV2.Annotation> annotations) {
        return new DocumentAttributes(metadata, annotations.stream().map(a -> new DocumentAttributes.Annotation(a.id(), a.start(), a.end(), a.kind(), a.text(), a.tags())).toList());
    }
    static Document convert(DocumentModelV2.Model model, String owner) {
        var fields = new HashMap<Integer,DocumentModelV2.Field>(); model.fields().forEach(f -> fields.put(f.runIndex(), f));
        var widths = new HashMap<Integer,double[]>(); model.tableWidths().forEach(w -> widths.put(w.runIndex(), w.widths().stream().mapToDouble(Double::doubleValue).toArray()));
        var runs = new ArrayList<DecorationModel>();
        long imagePixels = 0;
        for (var run : model.runs()) {
            Decoration decoration;
            if (run.image() != null) {
                var image = run.image();
                // Imported references cannot read host files or initiate network access.
                if (owner != null && !(image.url().startsWith("data:image/png;base64,") || image.url().startsWith("data:image/jpeg;base64,")))
                    throw new SecurityException("Import images must be embedded PNG/JPEG data");
                if (owner != null) {
                    int comma = image.url().indexOf(',');
                    String type = image.url().substring(5, image.url().indexOf(';'));
                    imagePixels += PluginImageUploads.validate(Base64.getDecoder().decode(image.url().substring(comma + 1)), type);
                    if (imagePixels > 16_777_216L) throw new IllegalArgumentException("Model images exceed aggregate decoding budget");
                }
                decoration = new ImageDecoration(image.url(), image.width(), image.height(), image.link());
            } else {
                var text = run.text(); var style = TextDecoration.builder().presets().foreground(text.foreground()).background(text.background())
                        .fontFamily(text.fontFamily()).fontSize(text.fontSize()).strikethrough(text.strikethrough()).underline(text.underline())
                        .url(text.url()).codeLanguage(text.codeLanguage());
                if (text.fontPosture() != null) style.fontPosture(FontPosture.valueOf(text.fontPosture()));
                if (text.fontWeight() != null) style.fontWeight(FontWeight.valueOf(text.fontWeight()));
                var field = fields.get(runs.size()); decoration = field == null ? style.build() : FieldDecoration.styled(field(field, owner), style.build());
            }
            runs.add(new DecorationModel(run.start(), run.length(), decoration, paragraph(run.paragraph(), widths.get(runs.size()))));
        }
        return new Document(model.rawText(), List.copyOf(runs), model.caretPosition(), page(model.layout()), headers(model.layout()), attributes(model.metadata(), model.annotations()));
    }
    private static ParagraphDecoration paragraph(PluginModelExport.Paragraph p, double[] widths) {
        if (p == null) return null;
        var builder = ParagraphDecoration.builder().presets().spacing(p.spacing()).insets(p.topInset(), p.rightInset(), p.bottomInset(), p.leftInset())
                .indentationLevel(p.indentation()).startNumber(p.startNumber()).pageBreakBefore(p.pageBreakBefore()).pageBreakAfter(p.pageBreakAfter());
        if (p.alignment() != null) builder.alignment(TextAlignment.valueOf(p.alignment()));
        if (p.graphicType() != null) builder.graphicType(ParagraphDecoration.GraphicType.valueOf(p.graphicType()));
        if (p.table() != null) {
            var t = p.table(); var alignment = new TextAlignment[t.rows()][t.columns()];
            for (int r = 0; r < t.rows(); r++) for (int c = 0; c < t.columns(); c++) alignment[r][c] = TextAlignment.valueOf(t.cellAlignment().get(r).get(c));
            builder.tableDecoration(new TableDecoration(t.rows(), t.columns(), alignment, widths == null ? new double[0] : widths));
        }
        return builder.build();
    }
    static Field field(DocumentModelV2.Field f, String owner) {
        return switch (f.type()) {
            case "PLUGIN_FIELD" -> {
                if (owner != null && !f.pluginId().equals(owner)) throw new SecurityException("Plugin field owner mismatch");
                yield new Fields.PluginField(f.name(), f.pluginId(), f.fieldType(), f.configJson(), f.value());
            }
            case "PAGE_NUMBER" -> new Fields.PageNumberField(f.name());
            case "PAGE_COUNT" -> new Fields.PageCountField(f.name());
            case "DATE" -> new Fields.DateField(f.name(), f.pattern(), java.util.Locale.forLanguageTag(f.locale()));
            case "TIME" -> new Fields.TimeField(f.name(), f.pattern(), java.util.Locale.forLanguageTag(f.locale()));
            case "DATE_TIME" -> new Fields.DateTimeField(f.name(), f.pattern(), java.util.Locale.forLanguageTag(f.locale()));
            case "DOCUMENT_TITLE" -> { var field = new Fields.DocumentTitleField(f.name()); field.setTitle(f.value()); yield field; }
            case "DOCUMENT_AUTHOR" -> { var field = new Fields.DocumentAuthorField(f.name()); field.setAuthor(f.value()); yield field; }
            case "DOCUMENT_SUBJECT" -> { var field = new Fields.DocumentSubjectField(f.name()); field.setSubject(f.value()); yield field; }
            case "VARIABLE" -> new Fields.VariableField(f.name(), f.value());
            case "FILENAME" -> new Fields.FileNameField();
            case "USER_NAME" -> new Fields.UserNameField();
            default -> throw new IllegalArgumentException("Unsupported field");
        };
    }
}
