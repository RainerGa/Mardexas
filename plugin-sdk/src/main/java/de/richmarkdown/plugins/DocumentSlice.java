/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Bounded snapshot range; offsets and total length count UTF-16 code units. */
public record DocumentSlice(String documentId, long revision, int totalLength, int start, String text, boolean readOnly) {
    /** Maximum number of UTF-16 code units returned by one document read. */
    public static final int MAX_TEXT_LENGTH = 65536;

    /** Validates range metadata before the host or plugin consumes it. */
    public DocumentSlice {
        Objects.requireNonNull(documentId);
        Objects.requireNonNull(text);
        if (documentId.isBlank() || revision < 0 || start < 0 || totalLength < start
                || text.length() > MAX_TEXT_LENGTH || text.length() > totalLength - start) throw new IllegalArgumentException("Invalid document slice");
        TextEdit.requireUnicode(text);
    }

    /** Captures a bounded range without splitting a surrogate pair, including empty ranges. */
    public static DocumentSlice from(DocumentSnapshot snapshot, int start, int end) {
        Objects.requireNonNull(snapshot);
        String text = snapshot.text();
        if (start < 0 || end < start || end > text.length() || end - start > MAX_TEXT_LENGTH
                || splitsSurrogate(text, start) || splitsSurrogate(text, end)) {
            throw new IllegalArgumentException("Range outside document, too large or inside surrogate pair");
        }
        return new DocumentSlice(snapshot.documentId(), snapshot.revision(), text.length(), start,
                text.substring(start, end), snapshot.readOnly());
    }

    private static boolean splitsSurrogate(String text, int position) {
        return position > 0 && position < text.length()
                && Character.isHighSurrogate(text.charAt(position - 1))
                && Character.isLowSurrogate(text.charAt(position));
    }
}
