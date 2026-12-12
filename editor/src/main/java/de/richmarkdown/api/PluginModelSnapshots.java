/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import com.gluonhq.richtextarea.model.ParagraphDecoration;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.plugins.PluginModelExport;
import de.richmarkdown.plugins.PluginFieldModelExport;
import java.util.ArrayList;
import java.util.List;

/** Host-only bounded copy. Never resolves images, evaluates fields or deserializes plugin objects. */
final class PluginModelSnapshots {
    private PluginModelSnapshots() { }

    static PluginModelExport.Model capture(Document source) {
        return capture(source, source.getCaretPosition());
    }

    record WithFields(PluginModelExport.Model model, List<PluginFieldModelExport.Field> fields) { }

    static WithFields captureFields(Document source, int caretPosition) {
        var fields = new ArrayList<PluginFieldModelExport.Field>();
        var model = capture(source, caretPosition, fields, false);
        return new WithFields(model, List.copyOf(fields));
    }

    static PluginModelExport.Model capture(Document source, int caretPosition) {
        return capture(source, caretPosition, null, false);
    }

    static WithFields captureResources(Document source, int caretPosition) {
        var fields = new ArrayList<PluginFieldModelExport.Field>();
        return new WithFields(capture(source, caretPosition, fields, true), List.copyOf(fields));
    }

    private record Captured(String text, List<PluginModelExport.Run> runs, PluginModelExport.Page page,
            List<PluginModelExport.HeaderFooter> headers) { }

    static de.richmarkdown.plugins.PluginSourceExport.Model captureSource(Document source, int caretPosition) {
        var fields = new ArrayList<PluginFieldModelExport.Field>();
        var captured = captureParts(source, fields, true, de.richmarkdown.plugins.PluginSourceExport.MAX_BYTES,
                de.richmarkdown.plugins.PluginSourceExport.MAX_RUNS);
        return new de.richmarkdown.plugins.PluginSourceExport.Model(captured.text(), captured.runs(), caretPosition,
                captured.page(), captured.headers(), fields);
    }

    static List<de.richmarkdown.plugins.DocumentModelV2.Field> captureLiveFields(Document source) {
        var fields = new ArrayList<de.richmarkdown.plugins.DocumentModelV2.Field>();
        for (int i = 0; i < source.getDecorations().size(); i++) {
            if (source.getDecorations().get(i).getDecoration() instanceof com.gluonhq.richtextarea.model.FieldDecoration field) fields.add(captureField(field, i));
            if (fields.size() > 1024) throw new IllegalArgumentException("Field budget");
        }
        return List.copyOf(fields);
    }
    private static de.richmarkdown.plugins.DocumentModelV2.Field captureField(com.gluonhq.richtextarea.model.FieldDecoration field, int index) {
                if (field.getField() instanceof com.gluonhq.richtextarea.model.Fields.PluginField plugin) {
                    return new de.richmarkdown.plugins.DocumentModelV2.Field(index, "PLUGIN_FIELD", plugin.getName(), "", "", plugin.getValue(),
                            plugin.getPluginId(), plugin.getFieldType(), plugin.getConfigJson());
                } else {
                    var stored = com.gluonhq.richtextarea.model.Fields.snapshotStored(field.getField());
                    return new de.richmarkdown.plugins.DocumentModelV2.Field(index, stored.type(), stored.name(),
                            stored.pattern() == null ? "" : stored.pattern(), stored.locale() == null ? "" : stored.locale(),
                            stored.value() == null ? "" : stored.value(), "", "", "");
                }
    }
    static de.richmarkdown.plugins.DocumentModelV2.Layout captureLiveLayout(Document source) {
        var page = source.getPageFormat(); var margin = page.getMargins();
        return new de.richmarkdown.plugins.DocumentModelV2.Layout(new PluginModelExport.Page(name(page.getPageSize()), name(page.getOrientation()),
                margin.getTop(), margin.getRight(), margin.getBottom(), margin.getLeft()), source.getHeadersFooters().stream().map(header ->
                    new PluginModelExport.HeaderFooter(name(header.getType()), name(header.getScope()), header.getContent(), header.getHeight(), header.getDistanceFromEdge())).toList());
    }

    private static Document canonicalImages(Document source) {
        Document result = source;
        for (int i = source.getDecorations().size() - 1; i >= 0; i--) {
            var run = source.getDecorations().get(i);
            if (!(run.getDecoration() instanceof ImageDecoration image)) continue;
            String fragment = source.getText().substring(run.getStart(), run.getStart() + run.getLength());
            if (fragment.equals(image.getUrl())) continue;
            String tail;
            if (fragment.startsWith(image.getUrl())) tail = fragment.substring(image.getUrl().length());
            else if (fragment.startsWith("\ufeff")) tail = fragment.substring(1);
            else throw new IllegalArgumentException("Unrecognized image representation");
            String text = image.getUrl() + tail;
            var runs = new ArrayList<com.gluonhq.richtextarea.model.DecorationModel>();
            runs.add(new com.gluonhq.richtextarea.model.DecorationModel(0, image.getUrl().length(), image, run.getParagraphDecoration()));
            if (!tail.isEmpty()) runs.add(new com.gluonhq.richtextarea.model.DecorationModel(image.getUrl().length(), tail.length(), TextDecoration.builder().presets().build(), run.getParagraphDecoration()));
            var attributes = result.getAttributes().edited(run.getStart(), fragment.length(), text.length());
            int caret = result.getCaretPosition();
            if (caret >= run.getStart() + fragment.length()) caret += text.length() - fragment.length();
            else if (caret > run.getStart()) caret = run.getStart() + image.getUrl().length();
            result = de.richmarkdown.features.editing.DocumentEdits.replace(result, run.getStart(), run.getStart() + run.getLength(), new Document(text, runs, 0));
            result = new Document(result.getText(), result.getDecorations(), caret, result.getPageFormat(), result.getHeadersFooters(), attributes);
        }
        return result;
    }

    static de.richmarkdown.plugins.DocumentModelV2.Model captureV2(Document source, int caret) {
        source = canonicalImages(new Document(source.getText(), source.getDecorations(), caret, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes()));
        caret = source.getCaretPosition();
        // Native piece tables coalesce adjacent equal text styles; expose the same
        // canonical segmentation for parsed and live documents, retaining fields.
        var normalized = new ArrayList<com.gluonhq.richtextarea.model.DecorationModel>();
        for (var run : source.getDecorations()) {
            var previous = normalized.isEmpty() ? null : normalized.getLast();
            if (previous != null && previous.getStart() + previous.getLength() == run.getStart()
                    && run.getDecoration() != null && run.getDecoration().getClass() == TextDecoration.class
                    && java.util.Objects.equals(previous.getDecoration(), run.getDecoration())
                    && java.util.Objects.equals(previous.getParagraphDecoration(), run.getParagraphDecoration())) {
                normalized.set(normalized.size() - 1, new com.gluonhq.richtextarea.model.DecorationModel(previous.getStart(),
                        previous.getLength() + run.getLength(), run.getDecoration(), run.getParagraphDecoration()));
            } else normalized.add(run);
        }
        source = new Document(source.getText(), normalized, caret, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
        var fields = new ArrayList<de.richmarkdown.plugins.DocumentModelV2.Field>();
        var widths = new ArrayList<de.richmarkdown.plugins.DocumentModelV2.TableWidths>();
        var plain = new ArrayList<com.gluonhq.richtextarea.model.DecorationModel>();
        for (var run : source.getDecorations()) {
            var decoration = run.getDecoration();
            if (decoration instanceof com.gluonhq.richtextarea.model.FieldDecoration field) {
                fields.add(captureField(field, plain.size()));
                decoration = field.textStyle();
            }
            var paragraph = run.getParagraphDecoration();
            if (paragraph != null && paragraph.hasTableDecoration()) {
                var values = java.util.Arrays.stream(paragraph.getTableDecoration().getColumnWidths()).boxed().toList();
                if (!values.isEmpty()) widths.add(new de.richmarkdown.plugins.DocumentModelV2.TableWidths(plain.size(), values));
            }
            plain.add(new com.gluonhq.richtextarea.model.DecorationModel(run.getStart(), run.getLength(), decoration, paragraph));
        }
        var captured = captureParts(new Document(source.getText(), plain, caret, source.getPageFormat(), source.getHeadersFooters()),
                null, false, de.richmarkdown.plugins.PluginSourceExport.MAX_BYTES, de.richmarkdown.plugins.PluginSourceExport.MAX_RUNS);
        var annotations = source.getAttributes().annotations().stream().map(a -> new de.richmarkdown.plugins.DocumentModelV2.Annotation(
                a.id(), a.start(), a.end(), a.kind(), a.text(), a.tags())).toList();
        return new de.richmarkdown.plugins.DocumentModelV2.Model(captured.text(), captured.runs(), caret,
                new de.richmarkdown.plugins.DocumentModelV2.Layout(captured.page(), captured.headers()), fields,
                source.getAttributes().properties(), annotations, widths);
    }

    private static PluginModelExport.Model capture(Document source, int caretPosition, List<PluginFieldModelExport.Field> fields, boolean resources) {
        var captured = captureParts(source, fields, resources, PluginModelExport.MAX_BYTES, PluginModelExport.MAX_RUNS);
        return new PluginModelExport.Model(captured.text(), captured.runs(), caretPosition, captured.page(), captured.headers());
    }

    private static Captured captureParts(Document source, List<PluginFieldModelExport.Field> fields, boolean resources, int maxText, int maxRuns) {
        if (source.getText().length() > maxText || source.getDecorations().size() > maxRuns
                || source.getHeadersFooters().size() > 8) throw new IllegalArgumentException("Document exceeds model export budget");
        var runs = new ArrayList<PluginModelExport.Run>();
        long cells = 0;
        for (var run : source.getDecorations()) {
            var paragraph = run.getParagraphDecoration();
            if (paragraph != null && paragraph.getTableDecoration() != null) {
                var table = paragraph.getTableDecoration(); cells += (long) table.getRows() * table.getColumns();
                if (cells > 4096) throw new IllegalArgumentException("Model exceeds aggregate table export budget");
            }
            PluginModelExport.Text text = null;
            PluginModelExport.Image image = null;
            var decoration = run.getDecoration();
            if (decoration != null && (decoration.getClass() == TextDecoration.class
                    || fields != null && decoration.getClass() == com.gluonhq.richtextarea.model.FieldDecoration.class)) {
                if (decoration.getClass() == com.gluonhq.richtextarea.model.FieldDecoration.class) {
                    var stored = com.gluonhq.richtextarea.model.Fields.snapshotStored(
                            ((com.gluonhq.richtextarea.model.FieldDecoration) decoration).getField());
                    fields.add(new PluginFieldModelExport.Field(runs.size(), stored.type(), stored.name(), stored.pattern(), stored.locale(), stored.value()));
                }
                var style = (TextDecoration) decoration;
                text = new PluginModelExport.Text(style.getForeground(), style.getBackground(), style.getFontFamily(), style.getFontSize(),
                        name(style.getFontPosture()), name(style.getFontWeight()), style.isStrikethrough(), style.isUnderline(), style.getURL(), style.getCodeLanguage());
            } else if (decoration != null && decoration.getClass() == ImageDecoration.class) {
                var style = (ImageDecoration) decoration;
                image = new PluginModelExport.Image(resources ? "resource:r" + runs.size() : style.getUrl(), style.getWidth(), style.getHeight(), style.getLink());
            } else throw new IllegalArgumentException("Unsupported stored decoration for lossless model export");
            runs.add(new PluginModelExport.Run(run.getStart(), run.getLength(), text, image, paragraph(paragraph)));
        }
        var headers = new ArrayList<PluginModelExport.HeaderFooter>();
        for (var header : source.getHeadersFooters()) headers.add(new PluginModelExport.HeaderFooter(name(header.getType()), name(header.getScope()),
                header.getContent(), header.getHeight(), header.getDistanceFromEdge()));
        var page = source.getPageFormat(); var margin = page.getMargins();
        return new Captured(source.getText(), List.copyOf(runs),
                new PluginModelExport.Page(name(page.getPageSize()), name(page.getOrientation()), margin.getTop(), margin.getRight(), margin.getBottom(), margin.getLeft()), List.copyOf(headers));
    }

    private static PluginModelExport.Paragraph paragraph(ParagraphDecoration value) {
        if (value == null) return null;
        if (value.getClass() != ParagraphDecoration.class) throw new IllegalArgumentException("Unsupported stored paragraph for lossless export");
        PluginModelExport.Table table = null;
        if (value.getTableDecoration() != null) {
            var source = value.getTableDecoration(); int rows = source.getRows(), columns = source.getColumns();
            if (source.getClass() != com.gluonhq.richtextarea.model.TableDecoration.class) {
                throw new IllegalArgumentException("Unsupported stored table for lossless export");
            }
            if (rows < 0 || columns < 0 || rows > 64 || columns > 64) throw new IllegalArgumentException("Model table exceeds export budget");
            var alignment = new ArrayList<List<String>>(); var matrix = source.getCellAlignment();
            if (matrix.length != rows) throw new IllegalArgumentException("Invalid stored table alignment");
            for (var row : matrix) {
                if (row.length != columns) throw new IllegalArgumentException("Invalid stored table row");
                var copied = new ArrayList<String>(); for (var cell : row) copied.add(name(cell)); alignment.add(copied);
            }
            table = new PluginModelExport.Table(rows, columns, alignment);
        }
        return new PluginModelExport.Paragraph(value.getSpacing(), name(value.getAlignment()), value.getTopInset(), value.getRightInset(), value.getBottomInset(),
                value.getLeftInset(), value.getIndentationLevel(), name(value.getGraphicType()), value.getStartNumber(), value.isPageBreakBefore(), value.isPageBreakAfter(), table);
    }

    private static String name(Enum<?> value) { return value == null ? null : value.name(); }
}
