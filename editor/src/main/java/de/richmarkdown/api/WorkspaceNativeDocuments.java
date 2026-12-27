/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.TextDecoration;
import com.gluonhq.richtextarea.model.FieldDecoration;
import de.richmarkdown.plugins.*;
import de.richmarkdown.features.tables.TableData;
import de.richmarkdown.features.tables.TableDocuments;
import de.richmarkdown.features.editing.ChapterModel;
import java.util.ArrayList;
import java.util.List;
import javafx.scene.text.TextAlignment;

/** Uses the same validated native editors as the individual plugin APIs. */
final class WorkspaceNativeDocuments {
    private static final Gson JSON = new Gson();
    private WorkspaceNativeDocuments() { }

    static Document edit(Document source, DocumentSnapshot snapshot, WorkspaceNative.Edit edit, String pluginId) {
        if (edit.scopeEnd() > snapshot.text().length()) throw new IllegalArgumentException("Edit scope outside document");
        var reference = new WorkspaceAutomation.Reference(snapshot.documentId(), snapshot.revision());
        return switch (edit.decode(reference)) {
            case DocumentFormatting format -> {
                format.validateAgainst(snapshot);
                ranges(edit, format.boundaryEdit());
                yield EditorPluginSession.formatted(source, format);
            }
            case DocumentLinks links -> {
                links.validateAgainst(snapshot);
                ranges(edit, links.boundaryEdit());
                yield PluginContentEdits.links(source, links);
            }
            case DocumentTableEdit table -> {
                table.validateAgainst(snapshot);
                var target = PluginTableEdits.read(source, new DocumentPosition(reference.id(), reference.revision(), table.position()), false);
                int end = target.end();
                if (table.operation() != DocumentTableEdit.Operation.INSERT && end < snapshot.text().length()) end++;
                edit.requireRange(target.start(), end);
                yield PluginTableEdits.apply(source, table);
            }
            case DocumentBlockEdit block -> {
                block.validateAgainst(snapshot);
                ranges(edit, block.boundaryEdit());
                yield PluginContentEdits.block(source, block);
            }
            case DocumentImageEdit image -> {
                image.validateAgainst(snapshot);
                ranges(edit, image.boundaryEdit());
                yield PluginContentEdits.image(source, image);
            }
            case DocumentModelV2.FieldEdit field -> {
                edit.requireRange(field.start(), field.end());
                yield PluginLiveDocuments.editField(source, field, pluginId);
            }
            case DocumentModelV2.LayoutEdit layout -> {
                edit.requireRange(0, snapshot.text().length());
                yield PluginLiveDocuments.layout(source, layout);
            }
            case DocumentModelV2.MetadataEdit metadata -> {
                edit.requireRange(0, snapshot.text().length());
                yield PluginLiveDocuments.metadata(source, metadata);
            }
            case DocumentModelV2.AnnotationsEdit annotations -> {
                edit.requireRange(0, snapshot.text().length());
                yield PluginLiveDocuments.annotations(source, annotations);
            }
            case DocumentModelV2.Transaction model -> {
                int start = model.start(), end = model.end();
                if (model.mode() == DocumentModelV2.ImportMode.REPLACE_DOCUMENT) {
                    start = 0; end = snapshot.text().length();
                } else if (model.mode() == DocumentModelV2.ImportMode.INSERT_AT_CARET) {
                    start = source.getCaretPosition(); end = start;
                }
                edit.requireRange(start, end);
                yield PluginLiveDocuments.importModel(source, model, pluginId);
            }
            case WorkspaceNative.TableTransform transform -> transform(source, snapshot, edit, transform);
            case WorkspaceNative.ChapterMove move -> {
                var chapters = ChapterModel.chapters(source);
                if (!ChapterModel.canMoveSibling(chapters, move.position(), move.direction())) throw new IllegalArgumentException("No adjacent chapter");
                int index = 0;
                while (chapters.get(index).start() != move.position()) index++;
                var selected = chapters.get(index);
                int next = index + move.direction();
                while (chapters.get(next).level() != selected.level()) next += move.direction();
                var adjacent = chapters.get(next);
                edit.requireRange(Math.min(selected.start(), adjacent.start()), Math.max(selected.end(), adjacent.end()));
                yield ChapterModel.moveSibling(source, move.position(), move.direction());
            }
            case WorkspaceNative.Compound compound -> {
                int scopeEnd = edit.scopeEnd();
                Document current = source;
                for (var operation : compound.operations()) {
                    if (operation.scopeStart() < edit.scopeStart() || operation.scopeEnd() > scopeEnd)
                        throw new IllegalArgumentException("Compound operation outside permitted range");
                    var updated = edit(current, new DocumentSnapshot(snapshot.documentId(), snapshot.revision(), current.getText(), false),
                            operation, pluginId);
                    scopeEnd += updated.getText().length() - current.getText().length();
                    current = updated;
                }
                yield current;
            }
            default -> throw new IllegalArgumentException("Unsupported native edit");
        };
    }

    private static Document transform(Document source, DocumentSnapshot snapshot, WorkspaceNative.Edit edit,
            WorkspaceNative.TableTransform operation) {
        var position = new DocumentPosition(snapshot.documentId(), snapshot.revision(), operation.position());
        position.validateAgainst(snapshot);
        PluginTableEdits.read(source, position, false);
        var target = TableDocuments.at(source, operation.position()).orElseThrow(() -> new IllegalArgumentException("No table"));
        edit.requireRange(target.start(), target.end());
        var table = target.data();
        int row = operation.row(), column = operation.column();
        List<TableData> result;
        if (operation.operation() == WorkspaceNative.TableAction.JOIN_NEXT) {
            int next = target.end();
            while (next < snapshot.text().length() && snapshot.text().charAt(next) == '\n') next++;
            PluginTableEdits.read(source, new DocumentPosition(snapshot.documentId(), snapshot.revision(), next), false);
            var second = TableDocuments.at(source, next).orElseThrow(() -> new IllegalArgumentException("No next table"));
            if (second.start() <= target.start()) throw new IllegalArgumentException("No adjacent table");
            edit.requireRange(target.start(), second.end());
            result = List.of(table.join(second.data(), operation.omitSecondHeader()));
            target = new TableDocuments.Located(target.start(), second.end(), table);
        } else if (operation.operation() == WorkspaceNative.TableAction.SPLIT) {
            result = table.split(row);
        } else {
            result = List.of(switch (operation.operation()) {
                case SORT -> table.sort(operation.columns().isEmpty() ? List.of(column) : operation.columns(),
                        operation.numeric(), operation.descending());
                case TRANSPOSE -> table.transpose();
                case DUPLICATE_ROW -> table.duplicateRow(row);
                case DUPLICATE_COLUMN -> table.duplicateColumn(column);
                case MOVE_ROW -> table.moveRow(row, operation.to());
                case MOVE_COLUMN -> table.moveColumn(column, operation.to());
                case SET_CELL -> table.replaceCell(row, column, operation.text());
                case CLEAR_CELL -> table.replaceCell(row, column, "");
                case PASTE -> table.paste(row, column, TableData.plain(operation.cells()));
                case CALCULATE -> table.replaceCell(operation.destinationRow(), operation.destinationColumn(),
                        table.calculate(column, TableData.Calculation.valueOf(operation.calculation().name())).toPlainString());
                case ALIGN_CELL, INSERT_ROW, REMOVE_ROW, INSERT_COLUMN, REMOVE_COLUMN -> changeShape(table, operation);
                default -> throw new IllegalArgumentException("Unsupported table operation");
            });
        }
        var insertion = TableDocuments.tables(result);
        var updated = PluginTableEdits.splice(source, target.start(), target.end(), insertion);
        return new Document(updated.getText(), updated.getDecorations(), updated.getCaretPosition(),
                updated.getPageFormat(), updated.getHeadersFooters(),
                source.getAttributes().edited(target.start(), target.end() - target.start(), insertion.getText().length()));
    }

    private static TableData changeShape(TableData table, WorkspaceNative.TableTransform operation) {
        var rows = new ArrayList<List<TableData.Cell>>();
        for (var row : table.rows()) rows.add(new ArrayList<>(row));
        int row = operation.row(), col = operation.column();
        switch (operation.operation()) {
            case INSERT_ROW -> rows.add(row, new ArrayList<>(java.util.Collections.nCopies(table.width(), new TableData.Cell(""))));
            case REMOVE_ROW -> rows.remove(row);
            case INSERT_COLUMN -> rows.forEach(cells -> cells.add(col, new TableData.Cell("")));
            case REMOVE_COLUMN -> rows.forEach(cells -> cells.remove(col));
            case ALIGN_CELL -> {
                var cell = rows.get(row).get(col);
                rows.get(row).set(col, new TableData.Cell(cell.text(), cell.decorations(), TextAlignment.valueOf(operation.alignment().name())));
            }
            default -> throw new IllegalArgumentException("Unsupported table shape operation");
        }
        return new TableData(rows);
    }

    private static void ranges(WorkspaceNative.Edit edit, DocumentEdit boundary) {
        for (var range : boundary.changes()) edit.requireRange(range.start(), range.end());
    }

    static JsonElement inspect(Document source, DocumentSnapshot snapshot, WorkspaceNative.Inspection kind, int start, int end) {
        var position = new DocumentPosition(snapshot.documentId(), snapshot.revision(), start);
        position.validateAgainst(snapshot);
        new DocumentPosition(snapshot.documentId(), snapshot.revision(), end).validateAgainst(snapshot);
        return switch (kind) {
            case OBJECTS -> JSON.toJsonTree(PluginDocumentObjects.read(source,
                    new DocumentObjects.Query(snapshot.documentId(), snapshot.revision(), start, 32), snapshot.readOnly()));
            case TABLE -> JSON.toJsonTree(PluginTableEdits.readRich(source, position, snapshot.readOnly()));
            case FORMATTING -> formatting(source, start, end);
            case FIELDS -> fields(source);
            case LAYOUT -> JSON.toJsonTree(PluginModelSnapshots.captureLiveLayout(source));
            case METADATA -> JSON.toJsonTree(source.getAttributes().properties());
            case ANNOTATIONS -> JSON.toJsonTree(source.getAttributes().annotations().stream().map(a ->
                    new DocumentModelV2.Annotation(a.id(), a.start(), a.end(), a.kind(), a.text(), a.tags())).toList());
            case MODEL -> JSON.toJsonTree(PluginModelSnapshots.captureV2(source, source.getCaretPosition()));
        };
    }

    private static JsonObject formatting(Document source, int start, int end) {
        var entries = new JsonArray();
        int next = end;
        for (var run : source.getDecorations()) {
            int a = Math.max(start, run.getStart()), b = Math.min(end, run.getStart() + run.getLength());
            if (a >= b) continue;
            if (entries.size() == 128) { next = a; break; }
            var value = new JsonObject();
            value.addProperty("start", a);
            value.addProperty("end", b);
            if (run.getDecoration() instanceof TextDecoration text) {
                value.addProperty("fontFamily", text.getFontFamily());
                value.addProperty("fontSize", text.getFontSize());
                value.addProperty("weight", text.getFontWeight() == null ? null : text.getFontWeight().name());
                value.addProperty("italic", text.getFontPosture() == javafx.scene.text.FontPosture.ITALIC);
                value.addProperty("underline", text.isUnderline());
                value.addProperty("strikethrough", text.isStrikethrough());
                value.addProperty("foreground", PluginTableEdits.color(text.getForeground()));
                value.addProperty("background", PluginTableEdits.color(text.getBackground()));
                value.addProperty("codeLanguage", text.getCodeLanguage());
                value.addProperty("link", text.getURL());
            } else value.addProperty("object", run.getDecoration() instanceof FieldDecoration ? "FIELD" : "IMAGE");
            entries.add(value);
        }
        var result = new JsonObject();
        result.add("runs", entries);
        result.addProperty("nextStart", next);
        return result;
    }

    private static JsonArray fields(Document source) {
        var result = new JsonArray();
        for (var field : PluginModelSnapshots.captureLiveFields(source)) {
            var run = source.getDecorations().get(field.runIndex());
            var value = JSON.toJsonTree(field).getAsJsonObject();
            value.addProperty("start", run.getStart());
            value.addProperty("end", run.getStart() + run.getLength());
            result.add(value);
        }
        return result;
    }
}
