/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginParagraphFormattingTest {
    private static final DocumentParagraphFormatting.Style HEADING = new DocumentParagraphFormatting.Style(
            2, null, null, null, null, null, null, null, null);

    @Test void requiresWholeParagraphsAndCurrentWritableRevision() {
        var snapshot = new DocumentSnapshot("doc", 3, "one😀\ntwo\n", false);
        var request = new DocumentParagraphFormatting("doc", 3,
                List.of(new DocumentParagraphFormatting.Span(0, 6, HEADING), new DocumentParagraphFormatting.Span(6, 10, HEADING),
                        new DocumentParagraphFormatting.Span(10, 10, HEADING)));
        assertDoesNotThrow(() -> request.validateAgainst(snapshot));
        assertThrows(ConcurrentModificationException.class, () -> request.validateAgainst(new DocumentSnapshot("doc", 4, snapshot.text(), false)));
        assertThrows(IllegalStateException.class, () -> request.validateAgainst(new DocumentSnapshot("doc", 3, snapshot.text(), true)));
        for (int[] range : new int[][]{{1, 6}, {0, 5}, {4, 6}, {6, 7}, {6, 6}, {11, 11}}) {
            var invalid = new DocumentParagraphFormatting("doc", 3, List.of(new DocumentParagraphFormatting.Span(range[0], range[1], HEADING)));
            assertThrows(IllegalArgumentException.class, () -> invalid.validateAgainst(snapshot));
        }
        assertDoesNotThrow(() -> new DocumentParagraphFormatting("doc", 0,
                List.of(new DocumentParagraphFormatting.Span(0, 0, HEADING))).validateAgainst(new DocumentSnapshot("doc", 0, "", false)));
    }

    @Test void boundsStyleValuesAndListSemantics() {
        for (int heading : new int[]{-1, 7}) assertThrows(IllegalArgumentException.class, () ->
                new DocumentParagraphFormatting.Style(heading, null, null, null, null, null, null, null, null));
        for (int indent : new int[]{-1, 17}) assertThrows(IllegalArgumentException.class, () ->
                new DocumentParagraphFormatting.Style(null, null, null, indent, null, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Style(null, null,
                DocumentParagraphFormatting.ListStyle.BULLETED, 0, null, null, null, null, null));
        for (int start : new int[]{0, 1_000_001}) assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Style(null, null,
                DocumentParagraphFormatting.ListStyle.NUMBERED, 1, start, null, null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Style(null, null, null, null, 5, null, null, null, null));
        for (double value : new double[]{Double.NaN, Double.POSITIVE_INFINITY, -1, 257}) {
            assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Insets(value, 0, 0, 0));
            assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Style(null, null, null, null, null, value, null, null, null));
        }
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting.Style(null, null, null, null, null, null, null, null, null));
        assertDoesNotThrow(() -> new DocumentParagraphFormatting.Style(6, DocumentParagraphFormatting.Alignment.JUSTIFY,
                DocumentParagraphFormatting.ListStyle.NUMBERED, 16, 1_000_000, 128.0,
                new DocumentParagraphFormatting.Insets(256, 256, 256, 256), true, false));
    }

    @Test void copiesBoundsAndRejectsOverlappingOrAmbiguousRanges() {
        var spans = new ArrayList<DocumentParagraphFormatting.Span>();
        spans.add(new DocumentParagraphFormatting.Span(0, 4, HEADING));
        var request = new DocumentParagraphFormatting("doc", 0, spans);
        spans.clear(); assertEquals(1, request.spans().size());
        assertThrows(UnsupportedOperationException.class, () -> request.spans().clear());
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting("doc", 0, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting("doc", 0,
                List.of(new DocumentParagraphFormatting.Span(0, 4, HEADING), new DocumentParagraphFormatting.Span(3, 5, HEADING))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting("doc", 0,
                List.of(new DocumentParagraphFormatting.Span(0, 0, HEADING), new DocumentParagraphFormatting.Span(0, 4, HEADING))));
        for (int i = 0; i < 1001; i++) spans.add(new DocumentParagraphFormatting.Span(i, i + 1, HEADING));
        assertThrows(IllegalArgumentException.class, () -> new DocumentParagraphFormatting("doc", 0, spans));
    }
}
