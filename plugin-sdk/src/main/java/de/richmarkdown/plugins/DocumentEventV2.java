/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
/** Bounded metadata and compact exported UTF-16 changes; no full text is sent. */
public record DocumentEventV2(String documentId, long revision, Kind kind, List<TextDelta> deltas,
        int caret, int selectionStart, int selectionEnd, long baseRevision) {
    public DocumentEventV2(String documentId, long revision, Kind kind, List<TextDelta> deltas,
            int caret, int selectionStart, int selectionEnd) {
        this(documentId, revision, kind, deltas, caret, selectionStart, selectionEnd, -1);
    }
    public enum Kind { OPENED, CHANGED, CARET_MOVED, SELECTION_CHANGED, SAVED, CLOSED }
    public record TextDelta(int start, int removedLength, int insertedLength) {
        public TextDelta { if (start < 0 || removedLength < 0 || insertedLength < 0) throw new IllegalArgumentException("Invalid text delta"); }
    }
    public DocumentEventV2 {
        new DocumentModelV2.Query(documentId, revision); Objects.requireNonNull(kind); deltas = List.copyOf(deltas);
        if (baseRevision < -1 || baseRevision > revision || deltas.size() > 256 || caret < 0 || selectionStart < 0 || selectionEnd < selectionStart) throw new IllegalArgumentException("Invalid event");
    }
}
