/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.Set;
import java.util.List;

/** Exact protocol envelopes, shared only by the trusted broker and runner. */
final class PluginWire {
    static final Gson JSON = new GsonBuilder().serializeNulls().create();
    private PluginWire() { }

    static de.richmarkdown.plugins.HostCapabilities capabilities(JsonElement value) throws IOException {
        try {
            var object = value.getAsJsonObject();
            fields(object, "apiVersion", "revision", "permissions", "maxMessageBytes");
            var permissions = new java.util.HashSet<String>();
            for (var item : object.getAsJsonArray("permissions")) {
                if (!permissions.add(string(item))) throw new IOException("Duplicate capability");
            }
            return new de.richmarkdown.plugins.HostCapabilities(index(object.get("apiVersion")),
                    index(object.get("revision")), permissions, index(object.get("maxMessageBytes")));
        } catch (RuntimeException invalid) { throw new IOException("Invalid capabilities", invalid); }
    }

    static JsonObject request(long id, String method, Object argument) {
        var object = new JsonObject();
        object.addProperty("id", id);
        object.addProperty("method", method);
        object.add("argument", JSON.toJsonTree(argument));
        return object;
    }

    static JsonObject response(long id, Object result) {
        var object = new JsonObject();
        object.addProperty("id", id);
        object.add("result", JSON.toJsonTree(result));
        return object;
    }

    static JsonObject failure(long id) {
        var object = new JsonObject();
        object.addProperty("id", id);
        object.addProperty("failed", true);
        return object;
    }

    static final int MAX_ACTIVATION_DIAGNOSTIC = 65536;

    static boolean activationMethod(String method) {
        return Set.of("activate", "file.formats", "renderers").contains(method);
    }

    static JsonObject activationFailure(long id, Throwable failure) {
        var result = failure(id);
        var text = new java.io.StringWriter();
        failure.printStackTrace(new java.io.PrintWriter(text));
        String diagnostic = text.toString();
        if (diagnostic.length() > MAX_ACTIVATION_DIAGNOSTIC) {
            String suffix = "\n[Diagnostic truncated]";
            diagnostic = diagnostic.substring(0, MAX_ACTIVATION_DIAGNOSTIC - suffix.length()) + suffix;
        }
        result.addProperty("diagnostic", diagnostic);
        return result;
    }

    static void fields(JsonObject object, String... fields) throws IOException {
        if (!object.keySet().equals(Set.of(fields))) throw new IOException("Invalid protocol fields");
    }

    static long id(JsonObject object) throws IOException {
        JsonElement value = object.get("id");
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("[1-9][0-9]{0,14}")) throw new IOException("Invalid request ID");
        return value.getAsLong();
    }

    static String string(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("Expected protocol string");
        }
        return value.getAsString();
    }

    static de.richmarkdown.plugins.PluginFileFormats.Catalog fileFormats(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "formats");
        var items = object.getAsJsonArray("formats");
        if (items.size() > 16) throw new IOException("Too many file formats");
        var formats = new java.util.ArrayList<de.richmarkdown.plugins.PluginFileFormats.Format>();
        for (var element : items) {
            var item = element.getAsJsonObject(); fields(item, "id", "title", "extension", "directions");
            var values = item.getAsJsonArray("directions");
            if (values.isEmpty() || values.size() > 2) throw new IOException("Invalid format directions");
            var directions = java.util.EnumSet.noneOf(de.richmarkdown.plugins.PluginFileFormats.Direction.class);
            for (var direction : values) {
                if (!directions.add(de.richmarkdown.plugins.PluginFileFormats.Direction.valueOf(string(direction)))) {
                    throw new IOException("Duplicate format direction");
                }
            }
            formats.add(new de.richmarkdown.plugins.PluginFileFormats.Format(string(item.get("id")),
                    string(item.get("title")), string(item.get("extension")), directions));
        }
        return new de.richmarkdown.plugins.PluginFileFormats.Catalog(formats);
    }

    static de.richmarkdown.plugins.PluginFileFormats.Request fileRequest(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "formatId", "direction", "text");
        return new de.richmarkdown.plugins.PluginFileFormats.Request(string(object.get("documentId")),
                string(object.get("formatId")), de.richmarkdown.plugins.PluginFileFormats.Direction.valueOf(string(object.get("direction"))),
                string(object.get("text")));
    }

    static de.richmarkdown.plugins.PluginFileFormats.Content fileContent(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "text");
        return new de.richmarkdown.plugins.PluginFileFormats.Content(string(object.get("text")));
    }

    static de.richmarkdown.plugins.PluginDocument document(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "blocks");
        var items = object.getAsJsonArray("blocks");
        if (items.size() > 256) throw new IOException("Too many document blocks");
        var result = new java.util.ArrayList<de.richmarkdown.plugins.PluginDocument.Block>();
        for (var element : items) {
            var block = element.getAsJsonObject(); fields(block, "paragraph", "image", "table");
            de.richmarkdown.plugins.PluginRenderers.Block paragraph = null;
            de.richmarkdown.plugins.DocumentImageEdit.Pixels pixels = null;
            de.richmarkdown.plugins.DocumentTable table = null;
            if (!block.get("paragraph").isJsonNull()) {
                var envelope = new JsonObject(); envelope.addProperty("handled", true);
                var blocks = new com.google.gson.JsonArray(); blocks.add(block.get("paragraph")); envelope.add("blocks", blocks);
                paragraph = renderResult(envelope).blocks().getFirst();
            }
            if (!block.get("image").isJsonNull()) {
                var image = block.getAsJsonObject("image"); fields(image, "width", "height", "rgba");
                pixels = new de.richmarkdown.plugins.DocumentImageEdit.Pixels(index(image.get("width")), index(image.get("height")), string(image.get("rgba")));
            }
            if (!block.get("table").isJsonNull()) {
                var envelope = new JsonObject(); envelope.addProperty("documentId", "rich"); envelope.addProperty("revision", 0);
                envelope.addProperty("position", 0); envelope.addProperty("operation", "INSERT"); envelope.add("table", block.get("table"));
                table = tableEdit(envelope).table();
            }
            result.add(new de.richmarkdown.plugins.PluginDocument.Block(paragraph, pixels, table));
        }
        return new de.richmarkdown.plugins.PluginDocument(result);
    }

    static de.richmarkdown.plugins.PluginDocument.Result documentResult(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "handled", "document");
        return new de.richmarkdown.plugins.PluginDocument.Result(renderBoolean(object.get("handled")),
                object.get("document").isJsonNull() ? null : document(object.get("document")));
    }

    static de.richmarkdown.plugins.PluginBinaryFiles.Request binaryRequest(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "formatId", "direction", "source", "data");
        return new de.richmarkdown.plugins.PluginBinaryFiles.Request(string(object.get("documentId")), string(object.get("formatId")),
                de.richmarkdown.plugins.PluginFileFormats.Direction.valueOf(string(object.get("direction"))),
                string(object.get("source")), string(object.get("data")));
    }

    static de.richmarkdown.plugins.PluginBinaryFiles.Content binaryContent(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "document", "data");
        return new de.richmarkdown.plugins.PluginBinaryFiles.Content(object.get("document").isJsonNull() ? null : document(object.get("document")),
                string(object.get("data")));
    }

    static de.richmarkdown.plugins.PluginModelExport.Request modelRequest(JsonElement value) throws IOException {
        return PluginModelWire.request(value);
    }

    static de.richmarkdown.plugins.PluginModelExport.Content modelContent(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "data");
        return new de.richmarkdown.plugins.PluginModelExport.Content(string(object.get("data")));
    }

    static int index(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("0|[1-9][0-9]{0,9}")) throw new IOException("Invalid range index");
        try { return Integer.parseInt(value.getAsString()); }
        catch (NumberFormatException invalid) { throw new IOException("Invalid range index", invalid); }
    }

    static de.richmarkdown.plugins.PluginRenderers.Catalog renderers(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "providers");
        var items = object.getAsJsonArray("providers");
        if (items.size() > 16) throw new IOException("Too many renderers");
        var providers = new java.util.ArrayList<de.richmarkdown.plugins.PluginRenderers.Provider>();
        for (var element : items) {
            var item = element.getAsJsonObject(); fields(item, "id", "title", "kind", "priority");
            var priority = item.get("priority");
            if (!priority.isJsonPrimitive() || !priority.getAsJsonPrimitive().isNumber()
                    || !priority.getAsString().matches("-?(0|[1-9][0-9]{0,2})")) throw new IOException("Invalid priority");
            providers.add(new de.richmarkdown.plugins.PluginRenderers.Provider(string(item.get("id")), string(item.get("title")),
                    de.richmarkdown.plugins.PluginRenderers.Kind.valueOf(string(item.get("kind"))), priority.getAsInt()));
        }
        return new de.richmarkdown.plugins.PluginRenderers.Catalog(providers);
    }

    static de.richmarkdown.plugins.PluginRenderers.Request renderRequest(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "providerId", "kind", "source");
        return new de.richmarkdown.plugins.PluginRenderers.Request(string(object.get("documentId")), revision(object.get("revision")),
                string(object.get("providerId")), de.richmarkdown.plugins.PluginRenderers.Kind.valueOf(string(object.get("kind"))),
                string(object.get("source")));
    }

    private static boolean renderBoolean(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()) throw new IOException("Expected boolean");
        return value.getAsBoolean();
    }

    static de.richmarkdown.plugins.PluginRenderers.Result renderResult(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "handled", "blocks");
        var items = object.getAsJsonArray("blocks");
        if (items.size() > 256) throw new IOException("Too many render blocks");
        var blocks = new java.util.ArrayList<de.richmarkdown.plugins.PluginRenderers.Block>();
        int count = 0;
        for (var element : items) {
            var block = element.getAsJsonObject(); fields(block, "heading", "runs");
            var values = block.getAsJsonArray("runs"); count += values.size();
            if (values.size() > 128 || count > 1024) throw new IOException("Too many render runs");
            var runs = new java.util.ArrayList<de.richmarkdown.plugins.PluginRenderers.Run>();
            for (var part : values) {
                var run = part.getAsJsonObject(); fields(run, "text", "bold", "italic", "underline", "code");
                runs.add(new de.richmarkdown.plugins.PluginRenderers.Run(string(run.get("text")), renderBoolean(run.get("bold")),
                        renderBoolean(run.get("italic")), renderBoolean(run.get("underline")), renderBoolean(run.get("code"))));
            }
            blocks.add(new de.richmarkdown.plugins.PluginRenderers.Block(index(block.get("heading")), runs));
        }
        return new de.richmarkdown.plugins.PluginRenderers.Result(renderBoolean(object.get("handled")), blocks);
    }

    static long revision(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !value.getAsString().matches("0|[1-9][0-9]{0,17}")) throw new IOException("Invalid revision");
        return value.getAsLong();
    }

    static de.richmarkdown.plugins.DocumentLinks links(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "spans");
        var spans = object.getAsJsonArray("spans");
        if (spans.isEmpty() || spans.size() > 1000) throw new IOException("Invalid link spans");
        var result = new java.util.ArrayList<de.richmarkdown.plugins.DocumentLinks.Span>();
        for (var element : spans) {
            var span = element.getAsJsonObject(); fields(span, "start", "end", "target");
            result.add(new de.richmarkdown.plugins.DocumentLinks.Span(index(span.get("start")), index(span.get("end")), string(span.get("target"))));
        }
        return new de.richmarkdown.plugins.DocumentLinks(string(object.get("documentId")), revision(object.get("revision")), result);
    }

    static de.richmarkdown.plugins.DocumentImageEdit imageEdit(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "start", "end", "image");
        de.richmarkdown.plugins.DocumentImageEdit.Pixels pixels = null;
        if (!object.get("image").isJsonNull()) {
            var image = object.getAsJsonObject("image"); fields(image, "width", "height", "rgba");
            pixels = new de.richmarkdown.plugins.DocumentImageEdit.Pixels(index(image.get("width")), index(image.get("height")), string(image.get("rgba")));
        }
        return new de.richmarkdown.plugins.DocumentImageEdit(string(object.get("documentId")), revision(object.get("revision")),
                index(object.get("start")), index(object.get("end")), pixels);
    }

    static de.richmarkdown.plugins.DocumentBlockEdit blockEdit(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "start", "end", "content");
        return new de.richmarkdown.plugins.DocumentBlockEdit(string(object.get("documentId")), revision(object.get("revision")),
                index(object.get("start")), index(object.get("end")), object.get("content").isJsonNull() ? null : string(object.get("content")));
    }

    static de.richmarkdown.plugins.DocumentCommand documentCommand(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        fields(object, "documentId", "revision", "kind", "start", "end");
        return new de.richmarkdown.plugins.DocumentCommand(string(object.get("documentId")), revision(object.get("revision")),
                de.richmarkdown.plugins.DocumentCommand.Kind.valueOf(string(object.get("kind"))),
                index(object.get("start")), index(object.get("end")));
    }

    static de.richmarkdown.plugins.DocumentParagraphFormatting paragraphFormatting(JsonElement value) throws IOException {
        var object = value.getAsJsonObject();
        fields(object, "documentId", "revision", "spans");
        string(object.get("documentId")); revision(object.get("revision"));
        var spans = object.getAsJsonArray("spans");
        if (spans.isEmpty() || spans.size() > 1000) throw new IOException("Invalid paragraph range count");
        for (var element : spans) {
            var span = element.getAsJsonObject(); fields(span, "start", "end", "style");
            index(span.get("start")); index(span.get("end"));
            var style = span.getAsJsonObject("style");
            fields(style, "headingLevel", "alignment", "listStyle", "indentation", "startNumber", "spacing",
                    "insets", "pageBreakBefore", "pageBreakAfter");
            for (String name : new String[]{"headingLevel", "indentation", "startNumber"}) {
                if (!style.get(name).isJsonNull()) index(style.get(name));
            }
            if (!style.get("alignment").isJsonNull()) {
                de.richmarkdown.plugins.DocumentParagraphFormatting.Alignment.valueOf(string(style.get("alignment")));
            }
            if (!style.get("listStyle").isJsonNull()) {
                de.richmarkdown.plugins.DocumentParagraphFormatting.ListStyle.valueOf(string(style.get("listStyle")));
            }
            for (String name : new String[]{"pageBreakBefore", "pageBreakAfter"}) {
                var flag = style.get(name);
                if (!flag.isJsonNull() && (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())) {
                    throw new IOException("Invalid paragraph flag");
                }
            }
            if (!style.get("spacing").isJsonNull()) finiteNumber(style.get("spacing"));
            if (!style.get("insets").isJsonNull()) {
                var insets = style.getAsJsonObject("insets"); fields(insets, "top", "right", "bottom", "left");
                for (String name : new String[]{"top", "right", "bottom", "left"}) finiteNumber(insets.get(name));
            }
        }
        return JSON.fromJson(object, de.richmarkdown.plugins.DocumentParagraphFormatting.class);
    }

    static de.richmarkdown.plugins.DocumentPosition position(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "position");
        return new de.richmarkdown.plugins.DocumentPosition(string(object.get("documentId")), revision(object.get("revision")), index(object.get("position")));
    }

    static de.richmarkdown.plugins.DocumentStructure.Query structure(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "start", "limit");
        return new de.richmarkdown.plugins.DocumentStructure.Query(string(object.get("documentId")), revision(object.get("revision")),
                index(object.get("start")), index(object.get("limit")));
    }

    static de.richmarkdown.plugins.DocumentFormatting formatting(JsonElement value) throws IOException {
        JsonObject formatting = value.getAsJsonObject();
        fields(formatting, "documentId", "revision", "spans");
        string(formatting.get("documentId"));
        JsonElement revision = formatting.get("revision");
        if (!revision.isJsonPrimitive() || !revision.getAsJsonPrimitive().isNumber()
                || !revision.getAsString().matches("0|[1-9][0-9]{0,17}")) throw new IOException("Invalid revision");
        if (formatting.getAsJsonArray("spans").size() > 1000) throw new IOException("Too many formatting spans");
        for (JsonElement element : formatting.getAsJsonArray("spans")) {
            JsonObject span = element.getAsJsonObject();
            if (span.has("style")) fields(span, "start", "end", "bold", "italic", "underline", "strikethrough", "style");
            else fields(span, "start", "end", "bold", "italic", "underline", "strikethrough");
            index(span.get("start"));
            index(span.get("end"));
            for (String attribute : List.of("bold", "italic", "underline", "strikethrough")) {
                JsonElement flag = span.get(attribute);
                if (!flag.isJsonNull() && (!flag.isJsonPrimitive() || !flag.getAsJsonPrimitive().isBoolean())) {
                    throw new IOException("Invalid formatting attribute");
                }
            }
            if (span.has("style") && !span.get("style").isJsonNull()) {
                JsonObject style = span.getAsJsonObject("style");
                fields(style, "fontFamily", "fontSize", "weight", "foreground", "background", "codeLanguage");
                for (String attribute : List.of("fontFamily", "weight", "foreground", "background", "codeLanguage")) {
                    if (!style.get(attribute).isJsonNull()) string(style.get(attribute));
                }
                if (!style.get("weight").isJsonNull()) {
                    de.richmarkdown.plugins.DocumentFormatting.Weight.valueOf(style.get("weight").getAsString());
                }
                JsonElement size = style.get("fontSize");
                if (!size.isJsonNull() && (!size.isJsonPrimitive() || !size.getAsJsonPrimitive().isNumber())) {
                    throw new IOException("Invalid font size");
                }
            }
        }
        return JSON.fromJson(formatting, de.richmarkdown.plugins.DocumentFormatting.class);
    }

    static de.richmarkdown.plugins.DocumentObjects.Query objects(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "start", "limit");
        return new de.richmarkdown.plugins.DocumentObjects.Query(string(object.get("documentId")), revision(object.get("revision")),
                index(object.get("start")), index(object.get("limit")));
    }

    static de.richmarkdown.plugins.DocumentTableEdit tableEdit(JsonElement value) throws IOException {
        var object = value.getAsJsonObject(); fields(object, "documentId", "revision", "position", "operation", "table");
        String id = string(object.get("documentId")); long expected = revision(object.get("revision"));
        int caret = index(object.get("position"));
        var operation = de.richmarkdown.plugins.DocumentTableEdit.Operation.valueOf(string(object.get("operation")));
        de.richmarkdown.plugins.DocumentTable table = null;
        if (!object.get("table").isJsonNull()) {
            var data = object.getAsJsonObject("table"); fields(data, "rows");
            var rows = data.getAsJsonArray("rows");
            if (rows.isEmpty() || rows.size() > de.richmarkdown.plugins.DocumentTable.MAX_DIMENSION) throw new IOException("Invalid table height");
            int width = rows.get(0).getAsJsonArray().size();
            if (width < 1 || width > de.richmarkdown.plugins.DocumentTable.MAX_DIMENSION) throw new IOException("Invalid table width");
            int total = 0;
            for (var element : rows) {
                var row = element.getAsJsonArray();
                if (row.size() != width) throw new IOException("Nonrectangular table");
                for (var valueCell : row) {
                    var cell = valueCell.getAsJsonObject();
                    if (cell.has("formatting") || cell.has("links")) fields(cell, "text", "alignment", "formatting", "links");
                    else fields(cell, "text", "alignment");
                    String text = string(cell.get("text")); total += text.length();
                    if (text.length() > de.richmarkdown.plugins.DocumentTable.Cell.MAX_TEXT_LENGTH
                            || total > de.richmarkdown.plugins.DocumentTable.MAX_TEXT_LENGTH) throw new IOException("Table text exceeds limit");
                    de.richmarkdown.plugins.DocumentTable.Alignment.valueOf(string(cell.get("alignment")));
                    if (cell.has("formatting")) {
                        var formats = cell.getAsJsonArray("formatting");
                        var links = cell.getAsJsonArray("links");
                        if (formats.size() + links.size() > de.richmarkdown.plugins.DocumentTable.MAX_SPANS) throw new IOException("Too many cell spans");
                        var nested = new JsonObject(); nested.addProperty("documentId", "cell"); nested.addProperty("revision", 0);
                        if (!formats.isEmpty()) { nested.add("spans", formats); formatting(nested); }
                        if (!links.isEmpty()) { nested.add("spans", links); links(nested); }
                    } else {
                        cell.add("formatting", new com.google.gson.JsonArray()); cell.add("links", new com.google.gson.JsonArray());
                    }
                }
            }
            table = JSON.fromJson(data, de.richmarkdown.plugins.DocumentTable.class);
        }
        return new de.richmarkdown.plugins.DocumentTableEdit(id, expected, caret, operation, table);
    }

    private static void finiteNumber(JsonElement value) throws IOException {
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()
                || !Double.isFinite(value.getAsDouble())) throw new IOException("Expected finite protocol number");
    }

    static de.richmarkdown.plugins.PluginContributions contributions(JsonElement value) throws IOException {
        JsonObject object = value.getAsJsonObject();
        if (object.has("settings")) fields(object, "commands", "inputRules", "settings");
        else fields(object, "commands", "inputRules");
        if (object.getAsJsonArray("commands").size() > 32 || object.getAsJsonArray("inputRules").size() > 1000) {
            throw new IOException("Too many contributions");
        }
        for (var command : object.getAsJsonArray("commands")) {
            var item = command.getAsJsonObject(); fields(item, "id", "title", "locations");
            string(item.get("id")); string(item.get("title"));
            if (item.getAsJsonArray("locations").size() > 5) throw new IOException("Too many command locations");
            for (var location : item.getAsJsonArray("locations")) {
                de.richmarkdown.plugins.PluginContributions.Location.valueOf(string(location));
            }
        }
        for (var rule : object.getAsJsonArray("inputRules")) {
            fields(rule.getAsJsonObject(), "pluginId", "trigger", "suffix");
            for (String field : new String[]{"pluginId", "trigger", "suffix"}) string(rule.getAsJsonObject().get(field));
        }
        if (object.has("settings") && !object.get("settings").isJsonNull()) {
            var schema = object.getAsJsonObject("settings"); fields(schema, "fields");
            if (schema.getAsJsonArray("fields").size() > 64) throw new IOException("Too many settings fields");
            for (var field : schema.getAsJsonArray("fields")) {
                var item = field.getAsJsonObject(); fields(item, "key", "title", "type", "defaultValue", "minimum", "maximum", "choices");
                for (String name : new String[]{"key", "title", "type", "defaultValue"}) string(item.get(name));
                de.richmarkdown.plugins.PluginSettings.Type.valueOf(string(item.get("type")));
                for (String name : new String[]{"minimum", "maximum"}) {
                    var number = item.get(name);
                    if (!number.isJsonNull() && (!number.isJsonPrimitive() || !number.getAsJsonPrimitive().isNumber()
                            || !number.getAsString().matches("0|-?[1-9][0-9]{0,9}"))) throw new IOException("Invalid settings bound");
                }
                if (item.getAsJsonArray("choices").size() > 32) throw new IOException("Too many choices");
                for (var choice : item.getAsJsonArray("choices")) string(choice);
            }
        }
        return JSON.fromJson(object, de.richmarkdown.plugins.PluginContributions.class);
    }
}
