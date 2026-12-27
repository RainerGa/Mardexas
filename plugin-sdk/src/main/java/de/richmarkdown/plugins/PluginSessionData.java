/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Volatile, revision-checked data scoped to one plugin activation. Values are UTF-8 text. */
public record PluginSessionData(String key, long revision, String value) {
    public PluginSessionData {
        if (key == null || !key.matches("[a-zA-Z0-9._-]{1,128}") || revision < 0
                || value == null || value.length() > 2_000_000) {
            throw new IllegalArgumentException("Invalid session data");
        }
        TextEdit.requireUnicode(value);
    }
}
