/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.util.Objects;
import java.util.List;
import java.util.HashSet;
import java.util.Set;

/** Typed native document operations for revision-guarded workspace transactions. */
public final class WorkspaceNative {
    private static final Gson JSON = new Gson();
    private WorkspaceNative() { }

    public enum Kind {
        FORMAT("document.format"), LINKS("document.links"), TABLE("document.tables"), BLOCK("document.blocks"),
        IMAGE("document.images"), FIELD("document.fields"), LAYOUT("document.layout"), METADATA("document.metadata"),
        ANNOTATIONS("document.annotations"), MODEL("document.model.import"), TABLE_TRANSFORM("document.tables"),
        CHAPTER_MOVE("document.paragraphs"), COMPOUND("document.edit");
        private final String grant;
        Kind(String grant) { this.grant = grant; }
        public String grant() { return grant; }
    }

    public enum Inspection {
        OBJECTS("document.structure"), TABLE("document.structure"), FORMATTING("document.format"),
        FIELDS("document.fields"), LAYOUT("document.layout"), METADATA("document.metadata"),
        ANNOTATIONS("document.annotations"), MODEL("document.model.import");
        private final String grant;
        Inspection(String grant) { this.grant = grant; }
        public String grant() { return grant; }
    }

    public enum TableAction { SORT, TRANSPOSE, DUPLICATE_ROW, DUPLICATE_COLUMN, MOVE_ROW, MOVE_COLUMN,
        SPLIT, JOIN_NEXT, SET_CELL, CLEAR_CELL, ALIGN_CELL, INSERT_ROW, REMOVE_ROW, INSERT_COLUMN,
        REMOVE_COLUMN, PASTE, CALCULATE }
    public enum Calculation { SUM, AVERAGE, MINIMUM, MAXIMUM }
    /** Row and column indices are zero-based. Sorting retains row zero as the header. */
    public record TableTransform(int position, TableAction operation, int row, int column, int to,
            List<Integer> columns, boolean numeric, boolean descending, DocumentTable.Alignment alignment,
            String text, List<List<String>> cells, Calculation calculation, boolean omitSecondHeader,
            int destinationRow, int destinationColumn) {
        public TableTransform {
            Objects.requireNonNull(operation);
            if (position < 0 || row < 0 || column < 0 || to < 0 || destinationRow < 0 || destinationColumn < 0)
                throw new IllegalArgumentException("Invalid table coordinates");
            columns = columns == null ? List.of() : List.copyOf(columns);
            cells = cells == null ? List.of() : List.copyOf(cells.stream().map(List::copyOf).toList());
            if (columns.size() > 64 || cells.size() > 64 || cells.stream().anyMatch(r -> r.size() > 64)
                    || text != null && text.length() > 8192) throw new IllegalArgumentException("Table transform budget");
            if (operation == TableAction.ALIGN_CELL) Objects.requireNonNull(alignment);
            if (operation == TableAction.SET_CELL) Objects.requireNonNull(text);
            if (operation == TableAction.CALCULATE) Objects.requireNonNull(calculation);
        }
    }

    public record ChapterMove(int position, int direction) {
        public ChapterMove {
            if (position < 0 || Math.abs(direction) != 1) throw new IllegalArgumentException("Invalid chapter move");
        }
    }

    /** Sequential native edits, with offsets relative to the preceding result. */
    public record Compound(List<Edit> operations) {
        public Compound {
            operations = List.copyOf(operations);
            if (operations.isEmpty() || operations.size() > 32 || operations.stream().anyMatch(e -> e.kind() == Kind.COMPOUND))
                throw new IllegalArgumentException("Invalid compound edit");
        }
    }

    /** Payload fields match the existing SDK records. The workspace supplies the document identity and revision. */
    public record Edit(Kind kind, JsonObject payload, int scopeStart, int scopeEnd) {
        public Edit {
            Objects.requireNonNull(kind);
            payload = Objects.requireNonNull(payload).deepCopy();
            if (scopeStart < 0 || scopeEnd < scopeStart || payload.toString().length() > 262144)
                throw new IllegalArgumentException("Native edit budget");
            if (payload.has("documentId") || payload.has("revision") || payload.has("query"))
                throw new IllegalArgumentException("Workspace supplies document identity");
        }
        @Override public JsonObject payload() { return payload.deepCopy(); }

        /** Decodes using an explicit allowlist of SDK records and their canonical constructors. */
        public Object decode(WorkspaceAutomation.Reference target) {
            validatePayload();
            var data = payload.deepCopy();
            data.addProperty("documentId", target.id());
            data.addProperty("revision", target.revision());
            data.add("query", JSON.toJsonTree(new DocumentModelV2.Query(target.id(), target.revision())));
            try { return switch (kind) {
                case FORMAT -> JSON.fromJson(data, DocumentFormatting.class);
                case LINKS -> JSON.fromJson(data, DocumentLinks.class);
                case TABLE -> JSON.fromJson(data, DocumentTableEdit.class);
                case BLOCK -> JSON.fromJson(data, DocumentBlockEdit.class);
                case IMAGE -> JSON.fromJson(data, DocumentImageEdit.class);
                case FIELD -> JSON.fromJson(data, DocumentModelV2.FieldEdit.class);
                case LAYOUT -> JSON.fromJson(data, DocumentModelV2.LayoutEdit.class);
                case METADATA -> JSON.fromJson(data, DocumentModelV2.MetadataEdit.class);
                case ANNOTATIONS -> JSON.fromJson(data, DocumentModelV2.AnnotationsEdit.class);
                case MODEL -> JSON.fromJson(data, DocumentModelV2.Transaction.class);
                case TABLE_TRANSFORM -> JSON.fromJson(data, TableTransform.class);
                case CHAPTER_MOVE -> JSON.fromJson(data, ChapterMove.class);
                case COMPOUND -> JSON.fromJson(data, Compound.class);
            }; } catch (RuntimeException invalid) {
                throw new IllegalArgumentException("Invalid native payload for " + kind, invalid);
            }
        }
        public Set<String> requiredPermissions(WorkspaceAutomation.Reference target) {
            Object decoded = decode(target);
            if (decoded instanceof DocumentTableEdit table) return table.requiredPermissions();
            if (decoded instanceof Compound compound) {
                var grants = new HashSet<String>();
                for (var operation : compound.operations()) grants.addAll(operation.requiredPermissions(target));
                return Set.copyOf(grants);
            }
            return Set.of(kind.grant());
        }
        private void validatePayload() {
            List<String> required = switch (kind) {
                case FORMAT, LINKS -> List.of("spans");
                case TABLE -> List.of("position", "operation", "table");
                case BLOCK -> List.of("start", "end", "content");
                case IMAGE -> List.of("start", "end", "image");
                case FIELD -> List.of("start", "end", "operation", "field");
                case LAYOUT -> List.of("layout");
                case METADATA -> List.of("properties");
                case ANNOTATIONS -> List.of("annotations");
                case MODEL -> List.of("mode", "start", "end", "model");
                case TABLE_TRANSFORM -> List.of("position", "operation");
                case CHAPTER_MOVE -> List.of("position", "direction");
                case COMPOUND -> List.of("operations");
            };
            requireFields(required);
            if (kind == Kind.TABLE_TRANSFORM) {
                var action = TableAction.valueOf(payload.get("operation").getAsString());
                requireFields(switch (action) {
                    case SORT -> payload.has("columns") && !payload.getAsJsonArray("columns").isEmpty()
                            ? List.of("columns") : List.of("column");
                    case DUPLICATE_ROW, SPLIT, INSERT_ROW, REMOVE_ROW -> List.of("row");
                    case DUPLICATE_COLUMN, INSERT_COLUMN, REMOVE_COLUMN -> List.of("column");
                    case MOVE_ROW -> List.of("row", "to");
                    case MOVE_COLUMN -> List.of("column", "to");
                    case CLEAR_CELL -> List.of("row", "column");
                    case SET_CELL -> List.of("row", "column", "text");
                    case ALIGN_CELL -> List.of("row", "column", "alignment");
                    case PASTE -> List.of("row", "column", "cells");
                    case CALCULATE -> List.of("column", "calculation", "destinationRow", "destinationColumn");
                    case TRANSPOSE, JOIN_NEXT -> List.of();
                });
            }
        }
        private void requireFields(List<String> required) {
            for (String key : required) {
                boolean nullable = (kind == Kind.TABLE && key.equals("table"))
                        || (kind == Kind.BLOCK && key.equals("content"))
                        || (kind == Kind.IMAGE && key.equals("image"))
                        || (kind == Kind.FIELD && key.equals("field"));
                if (!payload.has(key) || !nullable && payload.get(key).isJsonNull())
                    throw new IllegalArgumentException("Missing native payload field " + key);
            }
        }
        public void requireRange(int start, int end) {
            if (start < scopeStart || end < start || end > scopeEnd)
                throw new IllegalArgumentException("Native edit outside permitted range");
        }
    }
}
