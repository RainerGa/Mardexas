/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginModelExportTest {
    private static PluginModelExport.Page page() { return new PluginModelExport.Page("LETTER", "LANDSCAPE", 11, 22, 33, 44); }
    private static PluginModelExport.Text text(String url) {
        return new PluginModelExport.Text("#12345678", "transparent", "Serif", 19.25, "ITALIC", "THIN", true, true, url, "java");
    }
    @Test void metadataAndRawUnicodeAreCopiedWithoutNormalization() {
        var cell = new ArrayList<>(List.of("CENTER")); var rows = new ArrayList<List<String>>(List.of(cell));
        var table = new PluginModelExport.Table(1, 1, rows); cell.clear(); rows.clear();
        var paragraph = new PluginModelExport.Paragraph(3.5, "JUSTIFY", 2, 4, 6, 8, 3, "NUMBERED_LIST", 7, true, true, table);
        var runs = new ArrayList<>(List.of(new PluginModelExport.Run(0, 3, text("file:///literal/reference"), null, paragraph)));
        var headers = new ArrayList<>(List.of(new PluginModelExport.HeaderFooter("HEADER", "FIRST_PAGE", "日本語 😀 {page}", 24, 12)));
        var model = new PluginModelExport.Model("A😀", runs, 3, page(), headers); runs.clear(); headers.clear();
        assertEquals("A😀", model.rawText()); assertEquals("Serif", model.runs().getFirst().text().fontFamily());
        assertEquals(19.25, model.runs().getFirst().text().fontSize()); assertEquals("file:///literal/reference", model.runs().getFirst().text().url());
        assertEquals("CENTER", model.runs().getFirst().paragraph().table().cellAlignment().getFirst().getFirst());
        assertEquals("日本語 😀 {page}", model.headersFooters().getFirst().content());
        assertThrows(UnsupportedOperationException.class, () -> table.cellAlignment().getFirst().clear());
        assertEquals(model, new PluginModelExport.Request("doc", 1, "model", model).model());
        assertEquals("/wA=", new PluginModelExport.Content("/wA=").data());
    }
    @Test void aggregateMetadataObjectsAndRawBoundariesAreBounded() {
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model("😀", List.of(), 1, page(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model("😀", List.of(new PluginModelExport.Run(0, 1, text(null), null, null)), 0, page(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model("x".repeat(65536), List.of(new PluginModelExport.Run(0, 1, text(null), null, null)), 0, page(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model("", java.util.Collections.nCopies(513,
                new PluginModelExport.Run(0, 0, text(null), null, null)), 0, page(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model("", List.of(), 0, page(), java.util.Collections.nCopies(9,
                new PluginModelExport.HeaderFooter("FOOTER", "ALL_PAGES", "", 1, 1))));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Run(0, 0, text(null), new PluginModelExport.Image("x", 1, 1, null), null));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Text(null, null, null, Double.NaN, null, null, false, false, null, null));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Content("/w"));
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Table(1, 1, List.of(List.of("CUSTOM"))));
        assertDoesNotThrow(() -> new PluginModelExport.Model("😀".repeat(16384), List.of(), 0, page(), List.of()));
    }
    @Test void modelConsentRequiresSignedRevisionFive() throws Exception {
        String metadata = "{\"id\":\"example.model\",\"version\":\"1\",\"apiVersion\":1,\"publisher\":\"test\",\"entryPoint\":\"example.Model\",\"permissions\":[\"content.model\"],\"minimumApiRevision\":";
        for (int revision = 1; revision <= 4; revision++) {
            byte[] bytes = (metadata + revision + "}").getBytes(StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(bytes));
        }
        assertTrue(PluginPackages.readManifest((metadata + "5}").getBytes(StandardCharsets.UTF_8)).permissions().contains("content.model"));
    }
}
