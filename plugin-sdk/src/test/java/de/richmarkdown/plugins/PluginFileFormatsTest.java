/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginFileFormatsTest {
    @Test void boundedUnicodeIsPreservedAndLimitsCountUtf8Bytes() {
        String text = "Grüße 😀 日本語\r\n<script>literal</script>";
        assertEquals(text, new PluginFileFormats.Content(text).text());
        assertEquals(text, new PluginFileFormats.Request("doc", "literal", PluginFileFormats.Direction.IMPORT, text).text());
        assertDoesNotThrow(() -> new PluginFileFormats.Content("a".repeat(PluginFileFormats.MAX_BYTES)));
        assertDoesNotThrow(() -> new PluginFileFormats.Content("😀".repeat(PluginFileFormats.MAX_BYTES / 4)));
        for (String invalid : List.of("a".repeat(PluginFileFormats.MAX_BYTES + 1), "😀".repeat(PluginFileFormats.MAX_BYTES / 4 + 1),
                "\ud800", "\udfff", "a\0b")) {
            assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Content(invalid));
            assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Request("doc", "literal", PluginFileFormats.Direction.EXPORT, invalid));
        }
    }

    @Test void declarationsAreImmutableBoundedAndCannotSpecifyPathsOrControls() {
        var directions = java.util.EnumSet.of(PluginFileFormats.Direction.IMPORT);
        var format = new PluginFileFormats.Format("literal", "Literal 😀", "txt", directions);
        directions.clear(); assertEquals(Set.of(PluginFileFormats.Direction.IMPORT), format.directions());
        var list = new ArrayList<>(List.of(format)); var catalog = new PluginFileFormats.Catalog(list);
        list.clear(); assertEquals(List.of(format), catalog.formats());
        assertThrows(UnsupportedOperationException.class, () -> catalog.formats().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Catalog(List.of(format, format)));
        for (String extension : List.of("../txt", "*.txt", "txt;sh", "TXT", "", "a".repeat(13))) {
            assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Format("literal", "Text", extension, format.directions()));
        }
        assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Format("literal", "x\u202ey", "txt", format.directions()));
        assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Format("literal", "Text", "txt", Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginFileFormats.Catalog(java.util.stream.IntStream.range(0, 17)
                .mapToObj(index -> new PluginFileFormats.Format("format" + index, "Text", "txt", format.directions())).toList()));
    }

    @Test void newServicesPreserveDefaultBehaviorForOldImplementors() {
        try (Plugin old = new Plugin() {
            @Override public java.util.concurrent.CompletionStage<Void> activate(PluginContext context) {
                return java.util.concurrent.CompletableFuture.completedFuture(null);
            }
            @Override public void close() { }
        }) {
            assertTrue(old.fileFormats().formats().isEmpty());
            assertThrows(java.util.concurrent.CompletionException.class, () -> old.convertFile(
                    new PluginFileFormats.Request("doc", "literal", PluginFileFormats.Direction.IMPORT, "text")).toCompletableFuture().join());
        }
        assertEquals("file.import", PluginFileFormats.Direction.IMPORT.permission());
        assertEquals("file.export", PluginFileFormats.Direction.EXPORT.permission());
    }
}
