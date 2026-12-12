/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** The current caret in exported UTF-16 coordinates for one document revision. */
public record DocumentCaret(String documentId, long revision, int position) {
    public DocumentCaret {
        if (documentId == null || documentId.isBlank() || revision < 0 || position < 0) {
            throw new IllegalArgumentException("Invalid document caret");
        }
    }
}
