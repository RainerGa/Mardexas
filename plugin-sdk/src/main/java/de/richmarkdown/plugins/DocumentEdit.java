/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.ConcurrentModificationException;
import java.util.Objects;

/** An atomic set of ordered, nonoverlapping edits against one document revision. */
public record DocumentEdit(String documentId, long revision, List<TextEdit> changes) {
    /** Copies and validates the submitted changes. All ranges refer to the original snapshot. */
    public DocumentEdit {
        Objects.requireNonNull(documentId);
        changes = List.copyOf(changes);
        if (documentId.isBlank() || revision < 0 || changes.isEmpty() || changes.size() > 1000) {
            throw new IllegalArgumentException("Invalid edit transaction");
        }
        int previousEnd = -1;
        for (TextEdit change : changes) {
            if (change.start() < previousEnd) throw new IllegalArgumentException("Overlapping edits");
            previousEnd = change.end();
        }
    }

    /** Validates freshness and Unicode boundaries, then computes the proposed exported text. */
    public String applyTo(DocumentSnapshot snapshot) {
        validateAgainst(snapshot);
        var result = new StringBuilder();
        int position = 0;
        for (TextEdit change : changes) {
            result.append(snapshot.text(), position, change.start()).append(change.text());
            position = change.end();
        }
        return result.append(snapshot.text(), position, snapshot.text().length()).toString();
    }

    /** Checks freshness, access and ranges without allocating or copying document text. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        if (!documentId.equals(snapshot.documentId()) || revision != snapshot.revision()) {
            throw new ConcurrentModificationException("Document revision changed");
        }
        if (snapshot.readOnly()) throw new IllegalStateException("Document is read-only");
        String original = snapshot.text();
        for (TextEdit change : changes) {
            if (change.end() > original.length() || splitsSurrogate(original, change.start())
                    || splitsSurrogate(original, change.end())) {
                throw new IllegalArgumentException("Range outside document or inside surrogate pair");
            }
        }
    }

    private static boolean splitsSurrogate(String text, int position) {
        return position > 0 && position < text.length()
                && Character.isHighSurrogate(text.charAt(position - 1))
                && Character.isLowSurrogate(text.charAt(position));
    }
}
