/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginV2ToolsContractTest {
    @Test void boundedPatternsRejectBacktrackingAndUnboundedExpressions() {
        assertDoesNotThrow(() -> new EditorHooks.Pattern("todo ", false, true));
        assertDoesNotThrow(() -> new EditorHooks.Pattern("\\d{3} ", true, true));
        for (String pattern : List.of("(a+)+", ".*", "a{9999999}", "a|b", "[a-z]+")) assertThrows(IllegalArgumentException.class, () -> new EditorHooks.Pattern(pattern, true, true));
    }
    @Test void uiRejectsDuplicateIdsAndAggregateTextEvenInRootTable() {
        var child = UiNode.leaf("same", UiNode.Kind.LABEL, "Text", "");
        assertThrows(IllegalArgumentException.class, () -> new UiNode("root", UiNode.Kind.VBOX, "", "", true, true, false, 0, 100, List.of(), List.of(), List.of(), List.of(child, child)));
        var rows = new ArrayList<UiNode.Row>(); for (int i = 0; i < 65; i++) rows.add(new UiNode.Row("row" + i, Map.of("column", "x".repeat(4096))));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("table", UiNode.Kind.TABLE_VIEW, "", "", true, true, false, 0, 100, List.of(), List.of(new UiNode.Column("column", "Column", true)), rows, List.of()));
    }
    @Test void liveModelRejectsGapsDanglingFieldReferencesAndUnboundedImages() {
        var layout = new DocumentModelV2.Layout(new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72), List.of());
        var style = new PluginModelExport.Text("black", "transparent", "Serif", 14, "REGULAR", "NORMAL", false, false, null, null);
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("ab", List.of(new PluginModelExport.Run(1, 1, style, null, null)), 0, layout, List.of(), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentImageStreamEdit("doc", 1, "upload", 0, 0, "image/png", 16777217, "0".repeat(64), 0, "", false));
    }
}
