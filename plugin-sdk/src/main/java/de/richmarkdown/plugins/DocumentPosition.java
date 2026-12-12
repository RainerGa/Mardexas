/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** A revision-bound exported UTF-16 caret position, also usable in read-only documents. */
public record DocumentPosition(String documentId, long revision, int position) {
    /** Validates identity and nonnegative metadata. */
    public DocumentPosition {
        Objects.requireNonNull(documentId);
        if (documentId.isBlank() || revision < 0 || position < 0) throw new IllegalArgumentException("Invalid document position");
    }
    /** Checks identity, revision, range and Unicode boundaries without requiring write access. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        if (!documentId.equals(snapshot.documentId()) || revision != snapshot.revision()) {
            throw new java.util.ConcurrentModificationException("Document revision changed");
        }
        DocumentSlice.from(snapshot, position, position);
    }
}
