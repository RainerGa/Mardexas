/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Bounded settings descriptions and optimistic replacement transactions. Values are canonical strings. */
public final class PluginSettings {
    /** Maximum revision supported by the settings wire format. */
    public static final long MAX_REVISION = 999999999999999999L;
    private PluginSettings() { }

    /** Host-rendered control types; arbitrary widgets and executable validation are excluded. */
    public enum Type { BOOLEAN, INTEGER, TEXT, CHOICE }

    /** One declarative field. Only integer fields use minimum/maximum; only choice fields use choices. */
    public record Field(String key, String title, Type type, String defaultValue, Long minimum, Long maximum,
            List<String> choices) {
        /** Validates the complete definition, including its default value. */
        public Field {
            requireKey(key); requireText(title, 128, false); Objects.requireNonNull(type);
            choices = List.copyOf(choices);
            if (type == Type.INTEGER) {
                if (minimum == null || maximum == null || minimum > maximum || minimum < -1000000000L || maximum > 1000000000L) {
                    throw new IllegalArgumentException("Invalid integer bounds");
                }
            } else if (minimum != null || maximum != null) throw new IllegalArgumentException("Unexpected integer bounds");
            if (type == Type.CHOICE) {
                if (choices.isEmpty() || choices.size() > 32 || new HashSet<>(choices).size() != choices.size()) {
                    throw new IllegalArgumentException("Invalid choices");
                }
                for (String choice : choices) requireText(choice, 128, false);
            } else if (!choices.isEmpty()) throw new IllegalArgumentException("Unexpected choices");
            validate(type, defaultValue, minimum, maximum, choices);
        }

        /** Rejects noncanonical, out-of-range or unexpected field values. */
        public void validate(String value) { validate(type, value, minimum, maximum, choices); }

        private static void validate(Type type, String value, Long minimum, Long maximum, List<String> choices) {
            requireText(value, 1024, true);
            switch (type) {
                case BOOLEAN -> { if (!value.equals("true") && !value.equals("false")) throw new IllegalArgumentException("Invalid boolean"); }
                case INTEGER -> {
                    if (!value.matches("0|-?[1-9][0-9]{0,9}")) throw new IllegalArgumentException("Invalid integer");
                    long number = Long.parseLong(value);
                    if (number < minimum || number > maximum) throw new IllegalArgumentException("Integer outside bounds");
                }
                case CHOICE -> { if (!choices.contains(value)) throw new IllegalArgumentException("Unknown choice"); }
                case TEXT -> { /* The common text bound applies. */ }
            }
        }
    }

    /** Up to 64 uniquely named fields in stable presentation order. */
    public record Schema(List<Field> fields) {
        /** Copies the schema and rejects duplicate keys. */
        public Schema {
            fields = List.copyOf(fields);
            if (fields.size() > 64) throw new IllegalArgumentException("Too many settings fields");
            var keys = new HashSet<String>();
            for (Field field : fields) if (!keys.add(field.key())) throw new IllegalArgumentException("Duplicate setting key");
        }

        /** Resolves known valid stored values; new or incompatible fields use their declared defaults. */
        public Map<String, String> resolve(Map<String, String> stored) {
            var result = new HashMap<String, String>();
            for (Field field : fields) {
                String value = stored.get(field.key());
                if (value == null) value = field.defaultValue();
                try { field.validate(value); }
                catch (IllegalArgumentException invalid) { value = field.defaultValue(); }
                result.put(field.key(), value);
            }
            return Map.copyOf(result);
        }

        /** Validates a complete replacement; omitted or unknown keys are rejected. */
        public void validate(Map<String, String> values) {
            if (values.size() != fields.size()) throw new IllegalArgumentException("Settings keys differ from schema");
            for (Field field : fields) {
                String value = values.get(field.key());
                if (value == null) throw new IllegalArgumentException("Missing setting value");
                field.validate(value);
            }
        }
    }

    /** Immutable settings snapshot, scoped by the broker to the verified plugin and signing key. */
    public record Snapshot(long revision, Map<String, String> values) {
        /** Copies and bounds all values. */
        public Snapshot { requireRevision(revision); values = Map.copyOf(values); validateValues(values); }
    }

    /** Complete replacement against the most recently observed settings revision. */
    public record Update(long expectedRevision, Map<String, String> values) {
        /** Copies and bounds all values. */
        public Update { requireRevision(expectedRevision); values = Map.copyOf(values); validateValues(values); }
    }

    private static void validateValues(Map<String, String> values) {
        if (values.size() > 64) throw new IllegalArgumentException("Too many settings values");
        values.forEach((key, value) -> { requireKey(key); requireText(value, 1024, true); });
    }

    private static void requireRevision(long revision) {
        if (revision < 0 || revision > MAX_REVISION) throw new IllegalArgumentException("Invalid settings revision");
    }

    private static void requireKey(String key) {
        if (key == null || !key.matches("[a-zA-Z][a-zA-Z0-9._-]{0,63}")) throw new IllegalArgumentException("Invalid setting key");
    }

    private static void requireText(String text, int maximum, boolean emptyAllowed) {
        Objects.requireNonNull(text);
        if (text.length() > maximum || (!emptyAllowed && text.isBlank())
                || text.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
            throw new IllegalArgumentException("Invalid settings text");
        }
        TextEdit.requireUnicode(text);
    }
}
