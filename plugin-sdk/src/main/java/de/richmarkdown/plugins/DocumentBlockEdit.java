/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/**
 * Inserts, replaces or removes an atomic literal mention/tag block. No code or custom renderers.
 * The editor allows at most 1,024 blocks for insertion/replacement; removal can reduce larger documents.
 */
public record DocumentBlockEdit(String documentId, long revision, int start, int end, String content) {
    /** Null removes exactly one block; insertion uses an empty range. Content includes its @/# prefix. */
    public DocumentBlockEdit {
        new TextEdit(start, end, ""); Objects.requireNonNull(documentId);
        if (documentId.isBlank() || revision < 0 || content == null && start == end) {
            throw new IllegalArgumentException("Invalid block edit");
        }
        if (content != null) {
            TextEdit.requireUnicode(content);
            if (content.length() < 2 || content.length() > 256 || !content.equals(content.strip()) || content.charAt(1) == ' '
                    || !content.matches("[@#][\\p{L}\\p{N}\\p{P} ]+")) throw new IllegalArgumentException("Invalid block content");
        }
    }
    /** Validated ranges for shared Unicode, revision and atomic-object checks. */
    public DocumentEdit boundaryEdit() { return new DocumentEdit(documentId, revision, List.of(new TextEdit(start, end, ""))); }
    /** Requires a current writable document; the host also checks the target object kind. */
    public void validateAgainst(DocumentSnapshot snapshot) { boundaryEdit().validateAgainst(snapshot); }
}
