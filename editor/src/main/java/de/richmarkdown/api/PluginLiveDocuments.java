/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentModelV2;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.features.editing.DocumentEdits;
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
    static Document layout(Document source, de.richmarkdown.plugins.DocumentModelV2.LayoutEdit edit) {
        return new Document(source.getText(), source.getDecorations(), source.getCaretPosition(),
                PluginLiveDocuments.page(edit.layout()), PluginLiveDocuments.headers(edit.layout()), source.getAttributes());
    }
    static Document metadata(Document source, de.richmarkdown.plugins.DocumentModelV2.MetadataEdit edit) {
        return new Document(source.getText(), source.getDecorations(), source.getCaretPosition(),
                source.getPageFormat(), source.getHeadersFooters(), new com.gluonhq.richtextarea.model.DocumentAttributes(edit.properties(), source.getAttributes().annotations()));
    }
    static Document annotations(Document source, de.richmarkdown.plugins.DocumentModelV2.AnnotationsEdit edit) {
        var ids = new java.util.HashSet<String>();
        for (var annotation : edit.annotations()) {
            if (annotation.end() > source.getText().length() || !ids.add(annotation.id())) throw new IllegalArgumentException("Invalid annotation anchor");
            EditorPluginSession.validateAtomicBoundaries(source, new DocumentEdit(edit.query().documentId(), edit.query().revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(annotation.start(), annotation.end(), ""))));
        }
        return new Document(source.getText(), source.getDecorations(), source.getCaretPosition(), source.getPageFormat(), source.getHeadersFooters(),
                PluginLiveDocuments.attributes(source.getAttributes().properties(), edit.annotations()));
    }
    static Document importModel(Document source, de.richmarkdown.plugins.DocumentModelV2.Transaction edit, String pluginId) {
        var imported = PluginLiveDocuments.convert(edit.model(), pluginId);
        if (edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.REPLACE_DOCUMENT) return imported;
        int start = edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.INSERT_AT_CARET ? source.getCaretPosition() : edit.start();
        int end = edit.mode() == de.richmarkdown.plugins.DocumentModelV2.ImportMode.INSERT_AT_CARET ? start : edit.end();
        var boundary = new DocumentEdit(edit.documentId(), edit.revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(start, end, "")));
        boundary.validateAgainst(new DocumentSnapshot(edit.documentId(), edit.revision(), source.getText(), false)); EditorPluginSession.validateAtomicBoundaries(source, boundary);
        var result = DocumentEdits.replace(source, start, end, imported);
        var attributes = source.getAttributes().edited(start, end - start, imported.getText().length());
        var annotations = new java.util.ArrayList<>(attributes.annotations());
        for (var a : imported.getAttributes().annotations()) annotations.add(new com.gluonhq.richtextarea.model.DocumentAttributes.Annotation(
                a.id(), start + a.start(), start + a.end(), a.kind(), a.text(), a.tags()));
        if (annotations.stream().map(com.gluonhq.richtextarea.model.DocumentAttributes.Annotation::id).distinct().count() != annotations.size()) throw new IllegalArgumentException("Duplicate annotation ID");
        return new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(),
                new com.gluonhq.richtextarea.model.DocumentAttributes(attributes.properties(), annotations));
    }
    static Document editField(Document source, de.richmarkdown.plugins.DocumentModelV2.FieldEdit edit, String pluginId) {
        var boundary = new DocumentEdit(edit.query().documentId(), edit.query().revision(), java.util.List.of(new de.richmarkdown.plugins.TextEdit(edit.start(), edit.end(), "")));
        boundary.validateAgainst(new DocumentSnapshot(edit.query().documentId(), edit.query().revision(), source.getText(), false)); EditorPluginSession.validateAtomicBoundaries(source, boundary);
        com.gluonhq.richtextarea.model.DecorationModel previousField = null;
        if (edit.operation() != de.richmarkdown.plugins.DocumentModelV2.FieldOperation.INSERT) {
            var old = source.getDecorations().stream().filter(run -> run.getStart() == edit.start() && run.getStart() + run.getLength() == edit.end()
                    && run.getDecoration() instanceof com.gluonhq.richtextarea.model.FieldDecoration).findFirst().orElseThrow(() -> new IllegalArgumentException("Range must identify a field"));
            previousField = old;
            var field = ((com.gluonhq.richtextarea.model.FieldDecoration) old.getDecoration()).getField();
            if (field instanceof com.gluonhq.richtextarea.model.Fields.PluginField custom && !custom.getPluginId().equals(pluginId)) throw new SecurityException("Field belongs to another plugin");
        } else if (edit.start() != edit.end()) throw new IllegalArgumentException("Field insertion must be a point");
        String value = edit.operation() == de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE ? "" : edit.field().value();
        if (value.isEmpty() && edit.operation() != de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE) value = "\u200b";
        Document insertion;
        if (edit.operation() == de.richmarkdown.plugins.DocumentModelV2.FieldOperation.REMOVE) insertion = new Document("");
        else {
            var style = previousField == null ? com.gluonhq.richtextarea.model.TextDecoration.builder().presets().build()
                    : ((com.gluonhq.richtextarea.model.FieldDecoration)previousField.getDecoration()).textStyle();
            var decoration = com.gluonhq.richtextarea.model.FieldDecoration.styled(PluginLiveDocuments.field(edit.field(), pluginId), style);
            insertion = new Document(value, java.util.List.of(new com.gluonhq.richtextarea.model.DecorationModel(0, value.length(), decoration,
                    previousField == null ? com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build() : previousField.getParagraphDecoration())), 0);
        }
        var result = DocumentEdits.replace(source, edit.start(), edit.end(), insertion);
        return new Document(result.getText(), result.getDecorations(), result.getCaretPosition(), result.getPageFormat(), result.getHeadersFooters(),
                source.getAttributes().edited(edit.start(), edit.end() - edit.start(), value.length()));
    }
}
