/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import java.io.IOException;
import java.lang.reflect.*;

/** Strict primitive and record schema validation before bounded v2 constructors run. */
final class PluginV2Wire {
    private PluginV2Wire() { }
    static <T> T read(JsonElement value, Class<T> type) throws IOException {
        check(value, type, 0);
        try { return PluginWire.JSON.fromJson(value, type); }
        catch (RuntimeException invalid) { throw new IOException("Invalid v2 value", invalid); }
    }
    private static void checkJson(JsonElement value, int depth) throws IOException {
        if (depth > 48) throw new IOException("JSON nesting budget");
        if (value.isJsonObject()) {
            if (value.getAsJsonObject().size() > 256) throw new IOException("JSON object budget");
            for (var item : value.getAsJsonObject().entrySet()) checkJson(item.getValue(), depth + 1);
        } else if (value.isJsonArray()) {
            if (value.getAsJsonArray().size() > 4096) throw new IOException("JSON array budget");
            for (var item : value.getAsJsonArray()) checkJson(item, depth + 1);
        }
    }
    private static void check(JsonElement value, Type type, int depth) throws IOException {
        if (depth > 48 || value == null) throw new IOException("Invalid v2 schema");
        if (value.isJsonNull()) {
            if (type instanceof Class<?> primitive && primitive.isPrimitive()) throw new IOException("Null primitive");
            return; // Required reference values are checked by record constructors.
        }
        if (type instanceof ParameterizedType generic) {
            var raw = generic.getRawType(); var arguments = generic.getActualTypeArguments();
            if (raw == java.util.List.class || raw == java.util.Set.class) {
                if (!value.isJsonArray() || value.getAsJsonArray().size() > 4096) throw new IOException("Invalid list");
                for (var item : value.getAsJsonArray()) check(item, arguments[0], depth + 1);
            } else if (raw == java.util.Map.class) {
                if (!value.isJsonObject() || value.getAsJsonObject().size() > 256) throw new IOException("Invalid map");
                for (var item : value.getAsJsonObject().entrySet()) check(item.getValue(), arguments[1], depth + 1);
            } else throw new IOException("Unknown generic schema");
            return;
        }
        if (!(type instanceof Class<?> clazz)) throw new IOException("Unknown schema");
        if (clazz == com.google.gson.JsonObject.class || clazz == JsonElement.class) {
            if (clazz == com.google.gson.JsonObject.class && !value.isJsonObject()) throw new IOException("Expected JSON object");
            checkJson(value, depth);
        } else if (clazz.isRecord()) {
            if (!value.isJsonObject()) throw new IOException("Expected record");
            var parts = clazz.getRecordComponents();
            PluginWire.fields(value.getAsJsonObject(), java.util.Arrays.stream(parts).map(RecordComponent::getName).toArray(String[]::new));
            for (var part : parts) check(value.getAsJsonObject().get(part.getName()), part.getGenericType(), depth + 1);
        } else {
            if (!value.isJsonPrimitive()) throw new IOException("Expected primitive");
            var primitive = value.getAsJsonPrimitive();
            if (clazz == String.class || clazz.isEnum()) {
                if (!primitive.isString()) throw new IOException("Expected string");
                if (clazz.isEnum() && java.util.Arrays.stream(clazz.getEnumConstants()).noneMatch(item -> ((Enum<?>) item).name().equals(primitive.getAsString())))
                    throw new IOException("Unknown enum value");
            } else if ((clazz == boolean.class || clazz == Boolean.class)) {
                if (!primitive.isBoolean()) throw new IOException("Expected boolean");
            } else if ((clazz == int.class || clazz == Integer.class) || (clazz == long.class || clazz == Long.class) || (clazz == double.class || clazz == Double.class)) {
                if (!primitive.isNumber() || !(clazz == double.class || clazz == Double.class) && !primitive.getAsString().matches("-?(0|[1-9][0-9]*)")) throw new IOException("Expected number");
                try {
                    if ((clazz == int.class || clazz == Integer.class)) Integer.parseInt(primitive.getAsString());
                    if ((clazz == long.class || clazz == Long.class)) Long.parseLong(primitive.getAsString());
                } catch (NumberFormatException invalid) { throw new IOException("Number overflow", invalid); }
            } else throw new IOException("Unsupported primitive");
        }
    }
}
