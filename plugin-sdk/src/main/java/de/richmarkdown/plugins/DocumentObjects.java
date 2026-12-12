/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Objects;

/** Bounded object metadata, without image sources, decoding, file access or external navigation. */
public record DocumentObjects(String documentId, long revision, int totalLength, int start, int nextStart,
        boolean hasMore, boolean readOnly, List<Entry> entries) {
    /** Maximum entries per page. Link and block previews are independently bounded. */
    public static final int MAX_ENTRIES = 64;
    /** Maximum UTF-16 units per literal preview. A shortened preview is never an actionable URI. */
    public static final int MAX_PREVIEW_LENGTH = 512;
    /** Reads objects whose exported start is at or after start. Continue at nextStart at the same revision. */
    public record Query(String documentId, long revision, int start, int limit) {
        /** Checks scalar request bounds. */
        public Query {
            new DocumentPosition(documentId, revision, start);
            if (limit < 1 || limit > MAX_ENTRIES) throw new IllegalArgumentException("Invalid object page size");
        }
        /** Read-only documents are supported; revision, scope and surrogate boundaries must match. */
        public void validateAgainst(DocumentSnapshot snapshot) {
            new DocumentPosition(documentId, revision, start).validateAgainst(snapshot);
        }
    }
    /** An image, native atomic block, or linked text run. An image/block entry also carries its own link. */
    public enum Kind { IMAGE, BLOCK, LINK }
    /**
     * Exported bounds select the entire object. Image dimensions are layout metadata, -1 for unspecified.
     * Value is a literal block preview, otherwise empty. Link is a literal preview, never opened by this API.
     */
    public record Entry(int start, int end, Kind kind, int width, int height,
            String value, boolean valueTruncated, String link, boolean linkTruncated) {
        /** Bounds the data while allowing legacy host link text without treating it as a navigation request. */
        public Entry {
            Objects.requireNonNull(kind); Objects.requireNonNull(value); Objects.requireNonNull(link);
            TextEdit.requireUnicode(value); TextEdit.requireUnicode(link);
            if (start < 0 || end <= start || width < -1 || height < -1
                    || kind != Kind.IMAGE && (width != -1 || height != -1)
                    || kind != Kind.BLOCK && (!value.isEmpty() || valueTruncated)
                    || value.length() > MAX_PREVIEW_LENGTH || link.length() > MAX_PREVIEW_LENGTH
                    || valueTruncated && value.isEmpty() || linkTruncated && link.isEmpty()) {
                throw new IllegalArgumentException("Invalid object metadata");
            }
        }
    }
    /** Validates ordered, nonoverlapping entries and progressing continuation metadata. Empty final pages are valid. */
    public DocumentObjects {
        new DocumentPosition(documentId, revision, start);
        entries = List.copyOf(entries);
        if (totalLength < start || nextStart < start || nextStart > totalLength || entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("Invalid object page");
        }
        int end = start;
        for (var entry : entries) {
            if (entry.start() < end || entry.end() > totalLength) throw new IllegalArgumentException("Invalid object bounds");
            end = entry.end();
        }
        if (hasMore ? entries.isEmpty() || nextStart != end || nextStart >= totalLength
                : nextStart != totalLength) throw new IllegalArgumentException("Invalid object continuation");
    }
}
