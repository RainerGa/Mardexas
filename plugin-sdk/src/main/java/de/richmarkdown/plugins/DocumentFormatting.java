/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Atomic, revision-bound formatting of existing text; unset attributes are preserved. */
public record DocumentFormatting(String documentId, long revision, List<Span> spans) {
    /** Copies and bounds ordered, nonoverlapping spans. */
    public DocumentFormatting {
        Objects.requireNonNull(documentId);
        spans = List.copyOf(spans);
        if (documentId.isBlank() || revision < 0 || spans.isEmpty() || spans.size() > 1000) {
            throw new IllegalArgumentException("Invalid formatting transaction");
        }
        int previousEnd = -1;
        for (var span : spans) {
            if (span.start() < previousEnd) throw new IllegalArgumentException("Overlapping formatting");
            previousEnd = span.end();
        }
    }

    /** Uses the same revision, read-only and Unicode boundary checks as text edits. */
    public void validateAgainst(DocumentSnapshot snapshot) { boundaryEdit().validateAgainst(snapshot); }

    /** Validated ranges for host-side atomic object boundary checks; does not apply a text edit. */
    public DocumentEdit boundaryEdit() {
        return new DocumentEdit(documentId, revision, spans.stream().map(span -> new TextEdit(span.start(), span.end(), "")).toList());
    }

    /** Explicit style changes. Null means retain that attribute. */
    public record Span(int start, int end, Boolean bold, Boolean italic, Boolean underline, Boolean strikethrough,
            Style style) {
        /** Retains source and binary compatibility for the original boolean-only constructor. */
        public Span(int start, int end, Boolean bold, Boolean italic, Boolean underline, Boolean strikethrough) {
            this(start, end, bold, italic, underline, strikethrough, null);
        }

        /** Restricts formatting to nonempty ranges and at least one explicit attribute. */
        public Span {
            if (start < 0 || end <= start || (bold == null && italic == null && underline == null && strikethrough == null && style == null)
                    || (bold != null && style != null && style.weight() != null)) {
                throw new IllegalArgumentException("Invalid formatting span");
            }
        }
    }

    /** Font weights understood by the host; no JavaFX types cross the plugin boundary. */
    public enum Weight { THIN, EXTRA_LIGHT, LIGHT, NORMAL, MEDIUM, SEMI_BOLD, BOLD, EXTRA_BOLD, BLACK }

    /**
     * Additional character attributes. Null preserves the existing value. Colors use #RRGGBB or
     * #RRGGBBAA; size is finite and between 6 and 256 in host font-size units. Font names do not load external fonts.
     * An empty code language clears that metadata. Hyperlinks require a separate navigation contract.
     */
    public record Style(String fontFamily, Double fontSize, Weight weight, String foreground, String background,
            String codeLanguage) {
        /** Bounds data before the host constructs font or paint objects. */
        public Style {
            if (fontFamily == null && fontSize == null && weight == null && foreground == null
                    && background == null && codeLanguage == null) throw new IllegalArgumentException("Empty text style");
            if (fontFamily != null) requireLabel(fontFamily, 128, false);
            if (codeLanguage != null) requireLabel(codeLanguage, 64, true);
            if (fontSize != null && (!Double.isFinite(fontSize) || fontSize < 6 || fontSize > 256)) {
                throw new IllegalArgumentException("Invalid font size");
            }
            for (String color : new String[]{foreground, background}) {
                if (color != null && !color.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?")) {
                    throw new IllegalArgumentException("Invalid color");
                }
            }
        }

        private static void requireLabel(String value, int limit, boolean emptyAllowed) {
            if (value.length() > limit || (!emptyAllowed && value.isBlank())
                    || value.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)) {
                throw new IllegalArgumentException("Invalid style label");
            }
            TextEdit.requireUnicode(value);
        }
    }
}
