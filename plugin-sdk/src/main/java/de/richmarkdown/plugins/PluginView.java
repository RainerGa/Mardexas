/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Bounded plain-text views rendered by the host for one document revision. No HTML or UI code. */
public record PluginView(String documentId, long revision, List<Diagnostic> diagnostics, List<Panel> panels) {
    /** Aggregate UTF-16 budget for all diagnostic messages and panel titles/text in a single view. */
    public static final int MAX_TEXT_LENGTH = 131072;
    /** Copies and limits a complete replacement view. An empty view clears previous contributions. */
    public PluginView {
        Objects.requireNonNull(documentId);
        diagnostics = List.copyOf(diagnostics); panels = List.copyOf(panels);
        if (documentId.isBlank() || revision < 0 || diagnostics.size() > 256 || panels.size() > 4) {
            throw new IllegalArgumentException("Invalid plugin view");
        }
        long length = diagnostics.stream().mapToLong(diagnostic -> diagnostic.message().length()).sum()
                + panels.stream().mapToLong(panel -> (long) panel.title().length() + panel.text().length()).sum();
        if (length > MAX_TEXT_LENGTH) throw new IllegalArgumentException("Plugin view text budget exceeded");
    }

    /** Host styling chooses the final visual treatment. */
    public enum Severity { INFORMATION, WARNING, ERROR }

    /**
     * Diagnostic ranges refer to exported Java string offsets. Host-owned margin markers and
     * user-initiated navigation may expand a partial native object to its atomic editor range.
     * Publication alone never moves selection, focus or the viewport.
     */
    public record Diagnostic(int start, int end, Severity severity, String message) {
        /** Limits diagnostic text and rejects invalid ranges. */
        public Diagnostic {
            Objects.requireNonNull(severity); text(message, 512, false);
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid diagnostic range");
        }
    }

    /** Host-rendered heading and wrapping text; no remote resources or links are loaded. */
    public record Panel(String title, String text) {
        /** Limits each panel and disallows spoofing controls in headings. */
        public Panel { PluginView.text(title, 128, false); PluginView.text(text, 16384, true); }
    }

    private static void text(String value, int maximum, boolean multiline) {
        Objects.requireNonNull(value); TextEdit.requireUnicode(value);
        if (value.isBlank() || value.length() > maximum || value.codePoints().anyMatch(c ->
                Character.getType(c) == Character.FORMAT || (Character.isISOControl(c)
                        && !(multiline && (c == '\n' || c == '\t'))))) {
            throw new IllegalArgumentException("Invalid plugin view text");
        }
    }

    /** Ensures diagnostics do not refer to stale text or split Unicode pairs. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        if (!documentId.equals(snapshot.documentId()) || revision != snapshot.revision()) {
            throw new java.util.ConcurrentModificationException("Document revision changed");
        }
        // View publication is allowed on read-only documents; this does not grant edit capability.
        var writable = new DocumentSnapshot(documentId, revision, snapshot.text(), false);
        for (var diagnostic : diagnostics) new DocumentEdit(documentId, revision,
                List.of(new TextEdit(diagnostic.start(), diagnostic.end(), ""))).validateAgainst(writable);
    }
}
