/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Typed built-in editor actions. Positions count exported UTF-16 code units. */
public record DocumentCommand(String documentId, long revision, Kind kind, int start, int end) {
    /** A fixed catalog: no command strings, clipboard, files, dialogs or plugin-to-plugin calls. */
    public enum Kind { UNDO, REDO, SELECT_ALL, SELECT_RANGE, CLEAR_SELECTION, REVEAL_POSITION }

    /** Rejects ambiguous arguments; only range/reveal actions accept nonzero positions. */
    public DocumentCommand {
        Objects.requireNonNull(documentId); Objects.requireNonNull(kind);
        if (documentId.isBlank() || revision < 0 || start < 0 || end < start
                || kind == Kind.REVEAL_POSITION && start != end
                || kind != Kind.SELECT_RANGE && kind != Kind.REVEAL_POSITION && (start != 0 || end != 0)) {
            throw new IllegalArgumentException("Invalid document command");
        }
    }

    /** History access includes earlier user edits and must be granted separately from text editing. */
    public String requiredPermission() {
        return kind == Kind.UNDO || kind == Kind.REDO ? "document.history" : "document.selection";
    }

    /** Checks freshness, Unicode boundaries and history write access before execution. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        new DocumentPosition(documentId, revision, start).validateAgainst(snapshot);
        new DocumentPosition(documentId, revision, end).validateAgainst(snapshot);
        if (requiredPermission().equals("document.history") && snapshot.readOnly()) {
            throw new IllegalStateException("Document is read-only");
        }
    }

    /** Host acknowledgement; unavailable undo/redo returns performed=false without changing history. */
    public record Result(String documentId, long revision, boolean performed) {
        /** Validates host identity metadata. */
        public Result {
            Objects.requireNonNull(documentId);
            if (documentId.isBlank() || revision < 0) throw new IllegalArgumentException("Invalid command result");
        }
    }
}
