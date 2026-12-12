/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;

/** Temporary paragraph folds, composed with other host visibility sources. */
public record EditorFoldRanges(String documentId, long revision, List<Range> ranges) {
    public record Range(int start, int end) {
        public Range { if (start < 0 || end <= start) throw new IllegalArgumentException("Invalid fold"); }
    }
    public EditorFoldRanges {
        documentId = V2Checks.id(documentId); ranges = List.copyOf(ranges);
        if (revision < 0 || ranges.size() > 256) throw new IllegalArgumentException("Invalid fold budget");
    }
}
