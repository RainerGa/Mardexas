/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;

/** Complete stored document data. Field and table extensions are independent of the frozen v1 model. */
public final class DocumentModelV2 {
    private DocumentModelV2() { }
    public record Query(String documentId, long revision) {
        public Query { documentId = V2Checks.id(documentId); if (revision < 0) throw new IllegalArgumentException("Invalid revision"); }
    }
    public record Field(int runIndex, String type, String name, String pattern, String locale, String value,
            String pluginId, String fieldType, String configJson) {
        public Field {
            name = V2Checks.text(name, 128); value = V2Checks.text(value, 16384);
            pluginId = V2Checks.text(pluginId, 128); fieldType = V2Checks.text(fieldType, 128); configJson = V2Checks.text(configJson, 16384);
            pattern = V2Checks.text(pattern, 256); locale = V2Checks.text(locale, 128);
            if (runIndex < 0) throw new IllegalArgumentException("Field reference");
            if (type.equals("PLUGIN_FIELD")) {
                V2Checks.id(pluginId); V2Checks.id(fieldType);
                try { if (!com.google.gson.JsonParser.parseString(configJson).isJsonObject()) throw new IllegalArgumentException("Configuration must be an object"); }
                catch (com.google.gson.JsonParseException invalid) { throw new IllegalArgumentException("Invalid configuration", invalid); }
            } else {
                boolean formatted = Set.of("DATE", "TIME", "DATE_TIME").contains(type);
                new PluginFieldModelExport.Field(runIndex, type, name, formatted ? pattern : null, formatted ? locale : null,
                        Set.of("DOCUMENT_TITLE", "DOCUMENT_AUTHOR", "DOCUMENT_SUBJECT", "VARIABLE").contains(type) ? value : null);
                if (!pluginId.isEmpty() || !fieldType.isEmpty() || !configJson.isEmpty()) throw new IllegalArgumentException("Built-in plugin configuration");
            }
        }
    }
    public record RefreshRequest(String documentId, Field field) {
        public RefreshRequest { documentId = V2Checks.id(documentId); Objects.requireNonNull(field); }
    }
    public record Annotation(String id, int start, int end, String kind, String text, Map<String,String> tags) {
        public Annotation {
            id = V2Checks.id(id); text = V2Checks.text(text, 16384); tags = Map.copyOf(tags);
            if (!Set.of("COMMENT", "TAG", "REVIEW").contains(kind) || start < 0 || end < start || tags.size() > 32) throw new IllegalArgumentException("Invalid annotation");
            tags.forEach((key, value) -> { V2Checks.id(key); V2Checks.text(value, 1024); });
        }
    }
    public record TableWidths(int runIndex, List<Double> widths) {
        public TableWidths {
            widths = List.copyOf(widths);
            if (runIndex < 0 || widths.size() > 64 || widths.stream().anyMatch(width -> !Double.isFinite(width) || width <= 0 || width > 10000)) throw new IllegalArgumentException("Invalid table widths");
        }
    }
    public record Layout(PluginModelExport.Page page, List<PluginModelExport.HeaderFooter> headersFooters) {
        public Layout {
            Objects.requireNonNull(page); headersFooters = List.copyOf(headersFooters);
            if (headersFooters.size() > 8 || page.top() < 0 || page.right() < 0 || page.bottom() < 0 || page.left() < 0
                    || headersFooters.stream().anyMatch(header -> header.height() < 0 || header.distanceFromEdge() < 0 || header.content().length() > 16384))
                throw new IllegalArgumentException("Invalid layout");
        }
    }
    public record Model(String rawText, List<PluginModelExport.Run> runs, int caretPosition, Layout layout,
            List<Field> fields, Map<String,String> metadata, List<Annotation> annotations, List<TableWidths> tableWidths) {
        public Model {
            Objects.requireNonNull(layout); runs = List.copyOf(runs); fields = List.copyOf(fields); metadata = Map.copyOf(DocumentModelV2.metadata(metadata));
            annotations = List.copyOf(annotations); tableWidths = List.copyOf(tableWidths);
            new PluginSourceExport.Model(rawText, runs, caretPosition, layout.page(), layout.headersFooters(), List.of());
            if (rawText.length() > 524288 || runs.size() > 4096 || fields.size() > 1024 || annotations.size() > 1024 || tableWidths.size() > 512)
                throw new IllegalArgumentException("Live model budget");
            int cursor = 0;
            for (var run : runs) {
                if (run.start() != cursor) throw new IllegalArgumentException("Model runs must exactly cover text"); cursor += run.length();
                if (run.image() != null && !rawText.substring(run.start(), cursor).equals(run.image().url())) throw new IllegalArgumentException("Image run must contain its exported URL");

            }
            if (cursor != rawText.length()) throw new IllegalArgumentException("Incomplete model");
            var ids = new HashSet<Integer>();
            for (var field : fields) if (field.runIndex() >= runs.size() || runs.get(field.runIndex()).text() == null || !ids.add(field.runIndex())) throw new IllegalArgumentException("Invalid field reference");
            var annotationsIds = new HashSet<String>();
            for (var annotation : annotations) if (annotation.end() > rawText.length() || !annotationsIds.add(annotation.id())) throw new IllegalArgumentException("Invalid annotation anchor");
            ids.clear();
            for (var widths : tableWidths) if (widths.runIndex() >= runs.size() || runs.get(widths.runIndex()).paragraph() == null
                    || runs.get(widths.runIndex()).paragraph().table() == null
                    || !widths.widths().isEmpty() && widths.widths().size() != runs.get(widths.runIndex()).paragraph().table().columns() || !ids.add(widths.runIndex())) throw new IllegalArgumentException("Invalid table reference");
        }
    }
    public enum ImportMode { INSERT_AT_CARET, REPLACE_RANGE, REPLACE_DOCUMENT }
    public record Transaction(String documentId, long revision, ImportMode mode, int start, int end, Model model) {
        public Transaction { new Query(documentId, revision); Objects.requireNonNull(mode); Objects.requireNonNull(model); if (start < 0 || end < start) throw new IllegalArgumentException("Invalid range"); }
    }
    public record Snapshot(String documentId, long revision, Model model) {
        public Snapshot { new Query(documentId, revision); Objects.requireNonNull(model); }
    }
    public record LayoutEdit(Query query, Layout layout) { public LayoutEdit { Objects.requireNonNull(query); Objects.requireNonNull(layout); } }
    public record MetadataEdit(Query query, Map<String,String> properties) { public MetadataEdit { Objects.requireNonNull(query); properties = Map.copyOf(metadata(properties)); } }
    public record AnnotationsEdit(Query query, List<Annotation> annotations) {
        public AnnotationsEdit { Objects.requireNonNull(query); annotations = List.copyOf(annotations); if (annotations.size() > 1024) throw new IllegalArgumentException("Annotation budget"); }
    }
    public enum FieldOperation { INSERT, UPDATE, REMOVE }
    public record FieldEdit(Query query, FieldOperation operation, int start, int end, Field field) {
        public FieldEdit { Objects.requireNonNull(query); Objects.requireNonNull(operation); if (start < 0 || end < start || operation != FieldOperation.REMOVE && field == null) throw new IllegalArgumentException("Invalid field edit"); }
    }
    static Map<String,String> metadata(Map<String,String> source) {
        var copy = Map.copyOf(source); if (copy.size() > 128) throw new IllegalArgumentException("Metadata budget");
        copy.forEach((key, value) -> { V2Checks.id(key); V2Checks.text(value, 16384); }); return copy;
    }
}
