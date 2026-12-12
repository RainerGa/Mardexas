/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginSourceExportTest {
    private static final PluginModelExport.Page PAGE = new PluginModelExport.Page("A4", "PORTRAIT", 1, 2, 3, 4);
    private static final PluginModelExport.Text TEXT = new PluginModelExport.Text(null, null, "Serif", 12, null, null, false, false, null, null);
    private static PluginSourceExport.Model model(String text, List<PluginModelExport.Run> runs, int caret) {
        return new PluginSourceExport.Model(text, runs, caret, PAGE, List.of(), List.of());
    }
    @Test void largeUnicodeAndManyRunsAreImmutableWithoutChangingTheOldModelLimit() {
        String text = "Grüße 😀 日本語\n".repeat(10_000);
        var runs = new ArrayList<PluginModelExport.Run>();
        for (int i = 0; i < 513; i++) runs.add(new PluginModelExport.Run(0, text.length(), TEXT, null, null));
        var model = model(text, runs, text.length()); runs.clear();
        assertEquals(513, model.runs().size()); assertEquals(text, model.rawText());
        assertThrows(UnsupportedOperationException.class, () -> model.runs().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginModelExport.Model(text, List.of(), 0, PAGE, List.of()));
        assertThrows(IllegalArgumentException.class, () -> model("\ud800", List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> model("😀", List.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> model("😀", List.of(new PluginModelExport.Run(1, 1, TEXT, null, null)), 0));
    }
    @Test void sourceObjectAndUtf8BudgetsRejectOversizedModelsAndInvalidFieldReferences() {
        assertThrows(IllegalArgumentException.class, () -> model("日".repeat(PluginSourceExport.MAX_BYTES / 3 + 1), List.of(), 0));
        assertThrows(IllegalArgumentException.class, () -> model("", java.util.Collections.nCopies(PluginSourceExport.MAX_RUNS + 1,
                new PluginModelExport.Run(0, 0, TEXT, null, null)), 0));
        var huge = new PluginModelExport.Text(null, null, "日".repeat(PluginSourceExport.MAX_METADATA_BYTES / 3 + 1), 12, null, null, false, false, null, null);
        assertThrows(IllegalArgumentException.class, () -> model("x", List.of(new PluginModelExport.Run(0, 1, huge, null, null)), 0));
        var run = new PluginModelExport.Run(0, 1, TEXT, null, null);
        var field = new PluginFieldModelExport.Field(0, "VARIABLE", "stored", null, null, "value");
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Model("x", List.of(run), 0, PAGE, List.of(), List.of(field, field)));
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Model("x", List.of(), 0, PAGE, List.of(), List.of(field)));
    }
    @Test void sourceRangesAndCanonicalChunksAreBoundedBeforeDecoding() {
        var read = new PluginSourceExport.Read("doc", 7, "export", 2, 256);
        assertEquals("Aw==", new PluginSourceExport.Chunk(read, 3, "Aw==").data());
        assertEquals("", new PluginSourceExport.Chunk(new PluginSourceExport.Read("doc", 7, "export", 3, 1), 3, "").data());
        for (String invalid : List.of("Aw", "Ax==", "AAAD", "!", Base64.getEncoder().encodeToString(new byte[PluginSourceExport.MAX_CHUNK_BYTES + 1]))) {
            assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Chunk(read, 3, invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Read("doc", 7, "../path", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Read("doc", 7, "export", 0, PluginSourceExport.MAX_CHUNK_BYTES + 1));
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Chunk(read, 1, ""));
    }
    @Test void descriptorsRejectDuplicateAssetsUnboundedMetadataAndInvalidSummaries() {
        var resource = new PluginResources.Resource("r0", 0, "image/png", 1, null);
        assertEquals(1, new PluginSourceExport.Export("doc", 1, "literal", "export", 1, "a".repeat(64), List.of(resource)).length());
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Export("doc", 1, "literal", "export", 0, "a".repeat(64), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Export("doc", 1, "literal", "export", 1, "A".repeat(64), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginSourceExport.Export("doc", 1, "literal", "export", 1, "a".repeat(64), List.of(resource, resource)));
    }
}
