/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginRichContentTest {
    private static DocumentFormatting.Span bold(int start, int end) {
        return new DocumentFormatting.Span(start, end, true, null, null, null);
    }
    @Test void cellSpansUseRelativeUnicodeBoundsAndIndependentGrants() {
        var cell = new DocumentTable.Cell("a😀", DocumentTable.Alignment.CENTER, List.of(bold(1, 3)),
                List.of(new DocumentLinks.Span(0, 3, "https://example.org")));
        assertThrows(UnsupportedOperationException.class, () -> cell.formatting().clear());
        var table = new DocumentTable(List.of(List.of(cell)));
        assertEquals(Set.of("document.tables", "document.format", "document.links"),
                new DocumentTableEdit("doc", 1, 0, DocumentTableEdit.Operation.INSERT, table).requiredPermissions());
        assertEquals(Set.of("document.tables"), new DocumentTableEdit("doc", 1, 0, DocumentTableEdit.Operation.REMOVE, null).requiredPermissions());
        assertThrows(Exception.class, () -> new DocumentTable.Cell("a😀", DocumentTable.Alignment.LEFT, List.of(bold(1, 2)), List.of()));
        assertThrows(Exception.class, () -> new DocumentTable.Cell("a", DocumentTable.Alignment.LEFT, List.of(bold(0, 2)), List.of()));
        assertThrows(Exception.class, () -> new DocumentTable.Cell("abc", DocumentTable.Alignment.LEFT, List.of(bold(0, 2), bold(1, 3)), List.of()));
    }
    @Test void aggregateMetadataIsBoundedAcrossCellsInsteadOfOnlyPerCell() {
        var formats = java.util.stream.IntStream.range(0, 256).mapToObj(i -> bold(i, i + 1)).toList();
        var cell = new DocumentTable.Cell("x".repeat(256), DocumentTable.Alignment.LEFT, formats, List.of());
        new DocumentTable(List.of(List.of(cell, cell)));
        assertThrows(Exception.class, () -> new DocumentTable(List.of(List.of(cell, cell, cell))));
        var link = new DocumentLinks.Span(0, 1, "https://example.org/" + "x".repeat(2000));
        var linked = new DocumentTable.Cell("x", DocumentTable.Alignment.LEFT, List.of(), List.of(link));
        assertThrows(Exception.class, () -> new DocumentTable(List.of(java.util.Collections.nCopies(17, linked))));
    }
    @Test void objectQueriesCheckFreshnessAndPermitReadOnlyAndNonParagraphStarts() {
        var query = new DocumentObjects.Query("doc", 3, 1, 64);
        query.validateAgainst(new DocumentSnapshot("doc", 3, "a😀", true));
        assertThrows(Exception.class, () -> query.validateAgainst(new DocumentSnapshot("other", 3, "a😀", true)));
        assertThrows(Exception.class, () -> query.validateAgainst(new DocumentSnapshot("doc", 4, "a😀", true)));
        assertThrows(Exception.class, () -> new DocumentObjects.Query("doc", 3, 2, 1).validateAgainst(new DocumentSnapshot("doc", 3, "a😀", true)));
        assertThrows(Exception.class, () -> new DocumentObjects.Query("doc", 3, 0, 65));
        assertThrows(Exception.class, () -> new DocumentObjects.Query("doc", 3, 0, 0));
    }
    @Test void objectPagesRequireProgressAndOrderedBoundedMetadata() {
        var image = new DocumentObjects.Entry(3, 10, DocumentObjects.Kind.IMAGE, -1, 42, "", false, "file:/legacy", false);
        var page = new DocumentObjects("doc", 1, 100, 0, 10, true, true, List.of(image));
        assertEquals(10, page.nextStart());
        new DocumentObjects("doc", 1, 100, 10, 100, false, true, List.of());
        assertThrows(Exception.class, () -> new DocumentObjects("doc", 1, 100, 0, 0, true, true, List.of()));
        assertThrows(Exception.class, () -> new DocumentObjects("doc", 1, 100, 0, 11, true, true, List.of(image)));
        assertThrows(Exception.class, () -> new DocumentObjects("doc", 1, 100, 0, 10, true, true, List.of(image, image)));
        assertThrows(Exception.class, () -> new DocumentObjects.Entry(0, 1, DocumentObjects.Kind.IMAGE, -2, -1, "", false, "", false));
        assertThrows(Exception.class, () -> new DocumentObjects.Entry(0, 1, DocumentObjects.Kind.LINK, -1, -1, "", false, "x".repeat(513), true));
        assertThrows(Exception.class, () -> new DocumentObjects.Entry(0, 1, DocumentObjects.Kind.BLOCK, -1, -1, "\ud800", false, "", false));
    }
}
