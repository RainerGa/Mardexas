/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Latest document lifecycle state. Contains no filename or document content. Offsets in subsequent reads use UTF-16. */
public record DocumentEvent(String documentId, long revision, Kind kind, boolean readOnly) {
    /** Host events. Changed events may be coalesced while a plugin is busy or paused. */
    public enum Kind { OPENED, CHANGED, SAVED }
    /** Validates opaque scope and monotonic nonnegative revision. */
    public DocumentEvent {
        Objects.requireNonNull(documentId); Objects.requireNonNull(kind);
        if (documentId.isBlank() || documentId.length() > 128 || revision < 0) throw new IllegalArgumentException("Invalid document event");
        TextEdit.requireUnicode(documentId);
        if (documentId.codePoints().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Invalid document scope");
    }
}
