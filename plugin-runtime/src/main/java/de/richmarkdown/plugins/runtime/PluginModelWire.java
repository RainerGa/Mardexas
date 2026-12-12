/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import de.richmarkdown.plugins.PluginModelExport;
import java.io.IOException;
import java.util.ArrayList;
import static de.richmarkdown.plugins.runtime.PluginWire.*;

/** Strict revision 5 model decoder; no reflection-driven construction or host resource resolution. */
final class PluginModelWire {
    private PluginModelWire() { }

    static PluginModelExport.Request request(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "formatId", "model");
        return new PluginModelExport.Request(string(object.get("documentId")), revision(object.get("revision")),
                string(object.get("formatId")), model(object.get("model")));
    }

    static de.richmarkdown.plugins.PluginFieldModelExport.Request fieldRequest(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "source", "fields");
        var source = request(object.get("source")); var items = object.getAsJsonArray("fields");
        if (items.size() > PluginModelExport.MAX_RUNS) throw new IOException("Field budget exceeded");
        var result = new ArrayList<de.richmarkdown.plugins.PluginFieldModelExport.Field>();
        for (var item : items) {
            var field = item.getAsJsonObject(); fields(field, "runIndex", "type", "name", "pattern", "locale", "value");
            result.add(new de.richmarkdown.plugins.PluginFieldModelExport.Field(index(field.get("runIndex")), string(field.get("type")),
                    nullable(field.get("name")), nullable(field.get("pattern")), nullable(field.get("locale")), nullable(field.get("value"))));
        }
        return new de.richmarkdown.plugins.PluginFieldModelExport.Request(source, result);
    }

    static PluginModelExport.Model model(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "rawText", "runs", "caretPosition", "page", "headersFooters");
        var items = object.getAsJsonArray("runs"); var headers = object.getAsJsonArray("headersFooters");
        if (items.size() > PluginModelExport.MAX_RUNS || headers.size() > 8) throw new IOException("Model object budget exceeded");
        var runs = new ArrayList<PluginModelExport.Run>();
        for (var item : items) {
            var run = item.getAsJsonObject(); fields(run, "start", "length", "text", "image", "paragraph");
            runs.add(new PluginModelExport.Run(index(run.get("start")), index(run.get("length")),
                    run.get("text").isJsonNull() ? null : text(run.get("text")),
                    run.get("image").isJsonNull() ? null : image(run.get("image")),
                    run.get("paragraph").isJsonNull() ? null : paragraph(run.get("paragraph"))));
        }
        var footers = new ArrayList<PluginModelExport.HeaderFooter>();
        for (var item : headers) {
            var header = item.getAsJsonObject(); fields(header, "type", "scope", "content", "height", "distanceFromEdge");
            footers.add(new PluginModelExport.HeaderFooter(string(header.get("type")), string(header.get("scope")),
                    string(header.get("content")), metric(header.get("height")), metric(header.get("distanceFromEdge"))));
        }
        var page = object.getAsJsonObject("page"); fields(page, "size", "orientation", "top", "right", "bottom", "left");
        return new PluginModelExport.Model(string(object.get("rawText")), runs, index(object.get("caretPosition")),
                new PluginModelExport.Page(string(page.get("size")), string(page.get("orientation")), metric(page.get("top")),
                        metric(page.get("right")), metric(page.get("bottom")), metric(page.get("left"))), footers);
    }

    private static PluginModelExport.Text text(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        fields(object, "foreground", "background", "fontFamily", "fontSize", "fontPosture", "fontWeight", "strikethrough", "underline", "url", "codeLanguage");
        return new PluginModelExport.Text(nullable(object.get("foreground")), nullable(object.get("background")), nullable(object.get("fontFamily")),
                metric(object.get("fontSize")), nullable(object.get("fontPosture")), nullable(object.get("fontWeight")),
                flag(object.get("strikethrough")), flag(object.get("underline")), nullable(object.get("url")), nullable(object.get("codeLanguage")));
    }

    private static PluginModelExport.Image image(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "url", "width", "height", "link");
        return new PluginModelExport.Image(string(object.get("url")), integer(object.get("width")), integer(object.get("height")), nullable(object.get("link")));
    }

    private static PluginModelExport.Paragraph paragraph(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        fields(object, "spacing", "alignment", "topInset", "rightInset", "bottomInset", "leftInset", "indentation", "graphicType", "startNumber", "pageBreakBefore", "pageBreakAfter", "table");
        return new PluginModelExport.Paragraph(metric(object.get("spacing")), nullable(object.get("alignment")), metric(object.get("topInset")),
                metric(object.get("rightInset")), metric(object.get("bottomInset")), metric(object.get("leftInset")), integer(object.get("indentation")),
                nullable(object.get("graphicType")), index(object.get("startNumber")), flag(object.get("pageBreakBefore")), flag(object.get("pageBreakAfter")),
                object.get("table").isJsonNull() ? null : table(object.get("table")));
    }

    private static PluginModelExport.Table table(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "rows", "columns", "cellAlignment");
        int rows = index(object.get("rows")), columns = index(object.get("columns"));
        var items = object.getAsJsonArray("cellAlignment");
        if (rows > 64 || columns > 64 || items.size() != rows) throw new IOException("Invalid model table bounds");
        var result = new ArrayList<java.util.List<String>>();
        for (var item : items) {
            var row = item.getAsJsonArray(); if (row.size() != columns) throw new IOException("Invalid model row bounds");
            var alignment = new ArrayList<String>(); for (var cell : row) alignment.add(string(cell)); result.add(alignment);
        }
        return new PluginModelExport.Table(rows, columns, result);
    }

    private static String nullable(JsonElement value) throws IOException { return value.isJsonNull() ? null : string(value); }
    private static double metric(JsonElement value) throws IOException {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !Double.isFinite(value.getAsDouble())) {
            throw new IOException("Expected finite model number");
        }
        return value.getAsDouble();
    }
    private static int integer(JsonElement value) throws IOException {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber() || !value.getAsString().matches("-?(0|[1-9][0-9]{0,9})")) {
            throw new IOException("Expected model integer");
        }
        try { return Integer.parseInt(value.getAsString()); }
        catch (NumberFormatException invalid) { throw new IOException("Invalid model integer", invalid); }
    }
    private static boolean flag(JsonElement value) throws IOException {
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw new IOException("Expected model boolean");
        return value.getAsBoolean();
    }
}
