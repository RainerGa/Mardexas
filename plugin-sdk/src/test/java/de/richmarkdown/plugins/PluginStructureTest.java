/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginStructureTest {
    private static DocumentTable.Cell cell(String text) { return new DocumentTable.Cell(text, DocumentTable.Alignment.LEFT); }
    @Test void copiesTablesAndRejectsRaggedDimensionsAndOversizedText() {
        var row = new ArrayList<>(List.of(cell("😀")));
        var rows = new ArrayList<List<DocumentTable.Cell>>(List.of(row));
        var table = new DocumentTable(rows); row.clear(); rows.clear();
        assertEquals("😀", table.rows().getFirst().getFirst().text());
        assertThrows(UnsupportedOperationException.class, () -> table.rows().clear());
        assertThrows(UnsupportedOperationException.class, () -> table.rows().getFirst().clear());
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(List.of(List.of())));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(List.of(List.of(cell("a")), List.of(cell("b"), cell("c")))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(java.util.Collections.nCopies(65, List.of(cell("a")))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(List.of(java.util.Collections.nCopies(65, cell("a")))));
        assertThrows(IllegalArgumentException.class, () -> cell("a".repeat(4097)));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTable(List.of(java.util.Collections.nCopies(9, cell("a".repeat(4096))))));
    }
    @Test void rejectsEditorMarkersAndMalformedUnicodeBeforeHostParsing() {
        for (String text : List.of("\n", "\r", "\t", "\u200b", "\ufeff@block\ufeff", "\ufffc", "\u2063", "\u2065", "\u2028", "\u2029", "\ud800", "\udc00")) {
            assertThrows(IllegalArgumentException.class, () -> cell(text));
        }
        assertEquals("👨‍👩‍👧‍👦 <b>literal</b>", cell("👨‍👩‍👧‍👦 <b>literal</b>").text());
    }
    @Test void tableOperationsCheckRevisionWriteAccessAndUnicodePosition() {
        var table = new DocumentTable(List.of(List.of(cell("one"))));
        var edit = new DocumentTableEdit("doc", 3, 1, DocumentTableEdit.Operation.INSERT, table);
        edit.validateAgainst(new DocumentSnapshot("doc", 3, "a😀", false));
        assertThrows(Exception.class, () -> edit.validateAgainst(new DocumentSnapshot("doc", 4, "a😀", false)));
        assertThrows(Exception.class, () -> edit.validateAgainst(new DocumentSnapshot("other", 3, "a😀", false)));
        assertThrows(Exception.class, () -> edit.validateAgainst(new DocumentSnapshot("doc", 3, "a😀", true)));
        assertThrows(Exception.class, () -> new DocumentPosition("doc", 3, 2).validateAgainst(new DocumentSnapshot("doc", 3, "a😀", true)));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.REMOVE, table));
        assertThrows(IllegalArgumentException.class, () -> new DocumentTableEdit("doc", 3, 0, DocumentTableEdit.Operation.INSERT, null));
    }
    @Test void queriesAllowReadOnlyAndRequireParagraphStartsAndBoundedPageSizes() {
        var snapshot = new DocumentSnapshot("doc", 3, "a😀\n", true);
        new DocumentStructure.Query("doc", 3, 4, 1).validateAgainst(snapshot);
        new DocumentPosition("doc", 3, 1).validateAgainst(snapshot);
        assertThrows(Exception.class, () -> new DocumentStructure.Query("doc", 3, 1, 1).validateAgainst(snapshot));
        assertThrows(Exception.class, () -> new DocumentStructure.Query("doc", 3, 5, 1).validateAgainst(snapshot));
        assertThrows(Exception.class, () -> new DocumentStructure.Query("doc", 3, 0, 257));
        assertThrows(Exception.class, () -> new DocumentStructure.Query("doc", 3, 0, 0));
    }
    @Test void responseContractsRejectFalseBoundsAndNonprogressingPagination() {
        var table = new DocumentTable(List.of(List.of(cell("one"), cell("two"))));
        new DocumentTable.Snapshot("doc", 1, 2, 0, 7, table, false);
        assertThrows(Exception.class, () -> new DocumentTable.Snapshot("doc", 1, 2, 0, 6, table, false));
        assertThrows(Exception.class, () -> new DocumentTable.Snapshot("doc", 1, 2, 0, 7, null, false));
        var paragraph = new DocumentStructure.Paragraph(0, 0, 0, DocumentParagraphFormatting.Alignment.LEFT,
                DocumentParagraphFormatting.ListStyle.NONE, 0, 1, false, false, 0, 0);
        new DocumentStructure("doc", 1, 0, 0, 0, false, true, List.of(paragraph));
        assertThrows(Exception.class, () -> new DocumentStructure("doc", 1, 0, 0, 0, true, true, List.of(paragraph)));
        assertThrows(Exception.class, () -> new DocumentStructure("doc", 1, 0, 0, 0, false, true, List.of()));
    }
}
