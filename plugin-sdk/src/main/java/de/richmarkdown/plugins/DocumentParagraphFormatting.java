/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Atomic paragraph changes. Positions count exported UTF-16 units; ranges include terminating newlines. */
public record DocumentParagraphFormatting(String documentId, long revision, List<Span> spans) {
    /** Bounds and copies ordered, nonoverlapping paragraph ranges. */
    public DocumentParagraphFormatting {
        Objects.requireNonNull(documentId);
        spans = List.copyOf(spans);
        if (documentId.isBlank() || revision < 0 || spans.isEmpty() || spans.size() > 1000) {
            throw new IllegalArgumentException("Invalid paragraph transaction");
        }
        int previousEnd = -1;
        for (int i = 0; i < spans.size(); i++) {
            var span = spans.get(i);
            if (span.start() < previousEnd || (span.start() == span.end() && i != spans.size() - 1)) {
                throw new IllegalArgumentException("Overlapping paragraph ranges");
            }
            previousEnd = span.end();
        }
    }

    /** Checks revision, read-only state, Unicode and complete-paragraph boundaries. */
    public void validateAgainst(DocumentSnapshot snapshot) {
        boundaryEdit().validateAgainst(snapshot);
        String text = snapshot.text();
        for (var span : spans) {
            if ((span.start() > 0 && text.charAt(span.start() - 1) != '\n')
                    || (span.end() < text.length() && (span.end() == 0 || text.charAt(span.end() - 1) != '\n'))
                    || (span.start() == span.end() && span.end() != text.length())) {
                throw new IllegalArgumentException("Expected complete paragraph ranges");
            }
        }
    }

    /** Ranges for host-side atomic object boundary checks; no text is changed. */
    public DocumentEdit boundaryEdit() {
        return new DocumentEdit(documentId, revision,
                spans.stream().map(span -> new TextEdit(span.start(), span.end(), "")).toList());
    }

    /** A full paragraph range, including its newline when present. Empty final paragraphs use start == end. */
    public record Span(int start, int end, Style style) {
        /** Requires a style and a nonnegative range. */
        public Span {
            Objects.requireNonNull(style);
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid paragraph range");
        }
    }

    /** Host-supported paragraph alignments. */
    public enum Alignment { LEFT, CENTER, RIGHT, JUSTIFY }
    /** Explicit list changes; NONE removes the marker and, unless supplied, the list indentation. */
    public enum ListStyle { NONE, BULLETED, NUMBERED }

    /** Insets in host layout units, bounded independently to 0..256. */
    public record Insets(double top, double right, double bottom, double left) {
        /** Rejects non-finite, negative and excessive insets. */
        public Insets {
            for (double value : new double[]{top, right, bottom, left}) {
                if (!Double.isFinite(value) || value < 0 || value > 256) throw new IllegalArgumentException("Invalid paragraph inset");
            }
        }
    }

    /**
     * Null retains an attribute. Heading 0 selects body size/weight; 1..6 selects the host's canonical
     * heading size and bold weight, preserving other text attributes. Indentation is 0..16, spacing
     * 0..128; numbered-list start is 1..1,000,000 and requires an explicit NUMBERED list style.
     */
    public record Style(Integer headingLevel, Alignment alignment, ListStyle listStyle, Integer indentation,
            Integer startNumber, Double spacing, Insets insets, Boolean pageBreakBefore, Boolean pageBreakAfter) {
        /** Validates a nonempty patch before the host creates layout objects. */
        public Style {
            if (headingLevel == null && alignment == null && listStyle == null && indentation == null
                    && startNumber == null && spacing == null && insets == null
                    && pageBreakBefore == null && pageBreakAfter == null) throw new IllegalArgumentException("Empty paragraph style");
            if (headingLevel != null && (headingLevel < 0 || headingLevel > 6)) throw new IllegalArgumentException("Invalid heading level");
            if (indentation != null && (indentation < 0 || indentation > 16
                    || indentation == 0 && listStyle != null && listStyle != ListStyle.NONE)) {
                throw new IllegalArgumentException("Invalid paragraph indentation");
            }
            if (startNumber != null && (startNumber < 1 || startNumber > 1_000_000 || listStyle != ListStyle.NUMBERED)) {
                throw new IllegalArgumentException("Invalid numbered-list start");
            }
            if (spacing != null && (!Double.isFinite(spacing) || spacing < 0 || spacing > 128)) {
                throw new IllegalArgumentException("Invalid paragraph spacing");
            }
        }
    }
}
