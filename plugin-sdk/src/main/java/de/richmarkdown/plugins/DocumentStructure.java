/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Paginated paragraph metadata, using exported UTF-16 coordinates and no host objects or paths. */
public record DocumentStructure(String documentId, long revision, int totalLength, int start, int nextStart,
        boolean hasMore, boolean readOnly, List<Paragraph> paragraphs) {
    /** Maximum paragraphs returned by one request. */
    public static final int MAX_PARAGRAPHS = 256;
    /** A page starts at a paragraph boundary; continuation uses nextStart with the same revision. */
    public record Query(String documentId, long revision, int start, int limit) {
        /** Checks the requested page size. */
        public Query {
            new DocumentPosition(documentId, revision, start);
            if (limit < 1 || limit > MAX_PARAGRAPHS) throw new IllegalArgumentException("Invalid structure page size");
        }
        /** Checks revision and a complete-paragraph start, including the final empty paragraph. */
        public void validateAgainst(DocumentSnapshot snapshot) {
            new DocumentPosition(documentId, revision, start).validateAgainst(snapshot);
            if (start > 0 && snapshot.text().charAt(start - 1) != '\n') throw new IllegalArgumentException("Expected paragraph boundary");
        }
    }
    /** Paragraph bounds include the terminating newline; zero length is only used by the empty final paragraph. */
    public record Paragraph(int start, int end, int headingLevel, DocumentParagraphFormatting.Alignment alignment,
            DocumentParagraphFormatting.ListStyle listStyle, int indentation, int startNumber,
            boolean pageBreakBefore, boolean pageBreakAfter, int tableRows, int tableColumns, boolean codeBlock) {
        public Paragraph(int start, int end, int headingLevel, DocumentParagraphFormatting.Alignment alignment,
                DocumentParagraphFormatting.ListStyle listStyle, int indentation, int startNumber,
                boolean pageBreakBefore, boolean pageBreakAfter, int tableRows, int tableColumns) {
            this(start, end, headingLevel, alignment, listStyle, indentation, startNumber,
                    pageBreakBefore, pageBreakAfter, tableRows, tableColumns, false);
        }
        /** Validates scalar metadata without imposing mutation limits on existing host content. */
        public Paragraph {
            Objects.requireNonNull(alignment); Objects.requireNonNull(listStyle);
            if (start < 0 || end < start || headingLevel < 0 || headingLevel > 6 || indentation < 0 || startNumber < 1
                    || tableRows < 0 || tableColumns < 0 || (tableRows == 0) != (tableColumns == 0)) {
                throw new IllegalArgumentException("Invalid paragraph metadata");
            }
        }
    }
    /** Copies the bounded page and checks monotonic bounds and continuation metadata. */
    public DocumentStructure {
        new DocumentPosition(documentId, revision, start);
        paragraphs = List.copyOf(paragraphs);
        if (totalLength < start || nextStart < start || nextStart > totalLength || paragraphs.isEmpty()
                || paragraphs.size() > MAX_PARAGRAPHS) throw new IllegalArgumentException("Invalid structure page");
        int position = start;
        for (var paragraph : paragraphs) {
            if (paragraph.start() != position || paragraph.end() > totalLength
                    || paragraph.start() == paragraph.end() && paragraph.end() != totalLength) {
                throw new IllegalArgumentException("Invalid paragraph bounds");
            }
            position = paragraph.end();
        }
        if (position != nextStart || hasMore && nextStart <= start || !hasMore && nextStart != totalLength) {
            throw new IllegalArgumentException("Invalid structure continuation");
        }
    }
}
