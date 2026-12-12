/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.DecorationModel;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import de.richmarkdown.features.tables.TableData;
import de.richmarkdown.features.tables.TableDocuments;
import de.richmarkdown.plugins.DocumentPosition;
import de.richmarkdown.plugins.DocumentTable;
import de.richmarkdown.plugins.DocumentTableEdit;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.text.TextAlignment;

/** Bounded table conversion and splicing. Plugin values never supply decorations or resource locations. */
final class PluginTableEdits {
    private PluginTableEdits() { }

    static DocumentTable.Snapshot read(Document source, DocumentPosition query, boolean readOnly) {
        String text = source.getText();
        int start = text.lastIndexOf('\n', query.position() - 1) + 1;
        int end = text.indexOf('\n', start);
        if (end < 0) end = text.length();
        var paragraph = PluginDocumentStructure.decorationAt(source, start).getParagraphDecoration();
        if (paragraph == null || !paragraph.hasTableDecoration()) {
            return new DocumentTable.Snapshot(query.documentId(), query.revision(), query.position(), query.position(), query.position(), null, readOnly);
        }
        var table = paragraph.getTableDecoration();
        int height = table.getRows(), width = table.getColumns();
        if (height < 1 || height > DocumentTable.MAX_DIMENSION || width < 1 || width > DocumentTable.MAX_DIMENSION
                || end - start > DocumentTable.MAX_TEXT_LENGTH + height * width - 1) {
            throw new IllegalArgumentException("Host table exceeds plugin limits");
        }
        var alignment = table.getCellAlignment();
        if (alignment == null || alignment.length != height) throw new IllegalArgumentException("Invalid table alignment");
        for (var row : alignment) if (row == null || row.length != width) throw new IllegalArgumentException("Invalid table alignment");
        for (var run : source.getDecorations()) {
            if (run.getStart() >= end) break;
            if (run.getStart() + run.getLength() > start && !(run.getDecoration() instanceof TextDecoration)) {
                throw new IllegalArgumentException("Table contains embedded objects");
            }
        }
        String[] cells = text.substring(start, end).split("\u200b", -1);
        if (cells.length != height * width) throw new IllegalArgumentException("Invalid host table shape");
        var rows = new ArrayList<List<DocumentTable.Cell>>(height);
        for (int r = 0; r < height; r++) {
            var row = new ArrayList<DocumentTable.Cell>(width);
            for (int c = 0; c < width; c++) {
                row.add(new DocumentTable.Cell(cells[r * width + c], DocumentTable.Alignment.valueOf(alignment[r][c].name())));
            }
            rows.add(row);
        }
        return new DocumentTable.Snapshot(query.documentId(), query.revision(), query.position(), start, end, new DocumentTable(rows), readOnly);
    }

    static DocumentTable.Snapshot readRich(Document source, DocumentPosition query, boolean readOnly) {
        var plain = read(source, query, readOnly);
        if (plain.table() == null) return plain;
        var located = TableDocuments.at(source, query.position()).orElseThrow();
        var rows = new ArrayList<List<DocumentTable.Cell>>();
        int count = 0, metadata = 0;
        for (var row : located.data().rows()) {
            var cells = new ArrayList<DocumentTable.Cell>();
            for (var cell : row) {
                var formats = new ArrayList<de.richmarkdown.plugins.DocumentFormatting.Span>();
                var links = new ArrayList<de.richmarkdown.plugins.DocumentLinks.Span>();
                for (var run : cell.decorations()) {
                    if (run.getLength() == 0) continue;
                    var text = (TextDecoration) run.getDecoration();
                    if (++count > DocumentTable.MAX_SPANS) throw new IllegalArgumentException("Table metadata exceeds limit");
                    var style = new de.richmarkdown.plugins.DocumentFormatting.Style(text.getFontFamily(), text.getFontSize(),
                            de.richmarkdown.plugins.DocumentFormatting.Weight.valueOf(text.getFontWeight().name()),
                            color(text.getForeground()), color(text.getBackground()), text.getCodeLanguage());
                    metadata += style.fontFamily().length() + style.foreground().length() + style.background().length()
                            + (style.codeLanguage() == null ? 0 : style.codeLanguage().length());
                    int end = run.getStart() + run.getLength();
                    formats.add(new de.richmarkdown.plugins.DocumentFormatting.Span(run.getStart(), end, null,
                            text.getFontPosture() == javafx.scene.text.FontPosture.ITALIC, text.isUnderline(), text.isStrikethrough(), style));
                    if (text.getURL() != null && !text.getURL().isEmpty()) {
                        if (++count > DocumentTable.MAX_SPANS) throw new IllegalArgumentException("Table metadata exceeds limit");
                        metadata += text.getURL().length();
                        links.add(new de.richmarkdown.plugins.DocumentLinks.Span(run.getStart(), end, text.getURL()));
                    }
                    if (metadata > DocumentTable.MAX_METADATA_LENGTH) throw new IllegalArgumentException("Table metadata exceeds limit");
                }
                cells.add(new DocumentTable.Cell(cell.text(), DocumentTable.Alignment.valueOf(cell.alignment().name()), formats, links));
            }
            rows.add(cells);
        }
        return new DocumentTable.Snapshot(query.documentId(), query.revision(), query.position(), plain.start(), plain.end(),
                new DocumentTable(rows), readOnly);
    }

    private static String color(String value) {
        var color = javafx.scene.paint.Color.web(value);
        return String.format(java.util.Locale.ROOT, "#%02x%02x%02x%02x", Math.round(color.getRed() * 255),
                Math.round(color.getGreen() * 255), Math.round(color.getBlue() * 255), Math.round(color.getOpacity() * 255));
    }

    static Document apply(Document source, DocumentTableEdit edit) {
        EditorPluginSession.validateAtomicBoundaries(source, edit.boundaryEdit());
        var query = new DocumentPosition(edit.documentId(), edit.revision(), edit.position());
        // Inspect only table metadata for INSERT: even oversized existing tables must be rejected before allocation.
        int paragraphStart = source.getText().lastIndexOf('\n', edit.position() - 1) + 1;
        var paragraph = PluginDocumentStructure.decorationAt(source, paragraphStart).getParagraphDecoration();
        boolean existing = paragraph != null && paragraph.hasTableDecoration();
        if ((edit.operation() == DocumentTableEdit.Operation.INSERT) == existing) {
            throw new IllegalArgumentException("Table operation does not match target paragraph");
        }
        int start = edit.position(), end = start;
        String prefix = "", suffix = "";
        if (existing) {
            var target = read(source, query, false);
            start = target.start(); end = target.end();
            if (end < source.getText().length()) { end++; suffix = "\n"; }
        } else {
            if (start > 0 && source.getText().charAt(start - 1) != '\n') prefix = "\n";
            if (start < source.getText().length()) suffix = "\n";
        }
        Document table = edit.table() == null ? new Document("") : table(edit.table());
        var insertionRuns = new ArrayList<DecorationModel>();
        if (!prefix.isEmpty()) insertionRuns.add(DecorationModel.createDefaultDecorationModel(prefix.length()));
        for (var run : table.getDecorations()) {
            if (edit.table() != null) insertionRuns.add(new DecorationModel(prefix.length() + run.getStart(), run.getLength(), run.getDecoration(), run.getParagraphDecoration()));
        }
        if (!suffix.isEmpty()) insertionRuns.add(new DecorationModel(prefix.length() + table.getText().length(), 1,
                TextDecoration.builder().presets().build(), com.gluonhq.richtextarea.model.ParagraphDecoration.builder().presets().build()));
        if (insertionRuns.isEmpty()) insertionRuns.add(DecorationModel.createDefaultDecorationModel(0));
        return splice(source, start, end, new Document(prefix + table.getText() + suffix, insertionRuns, 0));
    }

    static Document table(DocumentTable table) {
        var rows = table.rows().stream().map(row -> row.stream().map(cell ->
                richCell(cell)).toList()).toList();
        return TableDocuments.tables(List.of(new TableData(rows)));
    }

    private static TableData.Cell richCell(DocumentTable.Cell cell) {
        Document document = new Document(cell.text());
        var snapshot = new de.richmarkdown.plugins.DocumentSnapshot("cell", 0, cell.text(), false);
        if (!cell.formatting().isEmpty()) {
            var formatting = new de.richmarkdown.plugins.DocumentFormatting("cell", 0, cell.formatting());
            formatting.validateAgainst(snapshot);
            document = EditorPluginSession.formatted(document, formatting);
        }
        if (!cell.links().isEmpty()) {
            var links = new de.richmarkdown.plugins.DocumentLinks("cell", 0, cell.links());
            links.validateAgainst(snapshot);
            document = PluginContentEdits.links(document, links);
        }
        return new TableData.Cell(cell.text(), document.getDecorations(), TextAlignment.valueOf(cell.alignment().name()));
    }

    static Document splice(Document source, int start, int end, Document insertion) {
        var result = new ArrayList<DecorationModel>();
        copy(source, 0, start, 0, result, false);
        for (var run : insertion.getDecorations()) result.add(new DecorationModel(start + run.getStart(), run.getLength(), run.getDecoration(), run.getParagraphDecoration()));
        copy(source, end, source.getText().length(), start + insertion.getText().length(), result,
                end < source.getText().length() || end == source.getText().length() && end > start && source.getText().endsWith("\n"));
        String text = source.getText().substring(0, start) + insertion.getText() + source.getText().substring(end);
        if (text.length() > 16 * 1024 * 1024) throw new IllegalArgumentException("Content edit exceeds document limit");
        return new Document(text, List.copyOf(result), start, source.getPageFormat(), source.getHeadersFooters(), source.getAttributes());
    }

    private static void copy(Document source, int start, int end, int target, List<DecorationModel> result, boolean keepEmptyTail) {
        for (var run : source.getDecorations()) {
            int a = Math.max(start, run.getStart()), b = Math.min(end, run.getStart() + run.getLength());
            if (b > a || keepEmptyTail && run.getLength() == 0 && run.getStart() == end) {
                result.add(new DecorationModel(target + a - start, b - a, run.getDecoration(), run.getParagraphDecoration()));
            }
        }
    }
}
