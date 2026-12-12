/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Shared bounded v2 wire-value validation. */
final class V2Checks {
    private V2Checks() { }
    static void values(java.util.Map<String,String> values) {
        if (values.size() > 256) throw new IllegalArgumentException("Value count budget");
        long length = 0;
        for (var entry : values.entrySet()) {
            id(entry.getKey()); text(entry.getValue(), 16384);
            length += entry.getKey().length() + entry.getValue().length();
        }
        if (length > 262144) throw new IllegalArgumentException("Aggregate value budget");
    }
    static String id(String value) {
        text(value, 128);
        if (!value.matches("[A-Za-z0-9_.:-]{1,128}")) throw new IllegalArgumentException("Invalid identifier");
        return value;
    }
    static String text(String value, int limit) {
        java.util.Objects.requireNonNull(value); TextEdit.requireUnicode(value);
        if (value.length() > limit || value.indexOf('\0') >= 0) throw new IllegalArgumentException("Text budget exceeded");
        return value;
    }
}
