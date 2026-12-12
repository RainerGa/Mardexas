/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginRenderersTest {
    private static PluginRenderers.Run run(String text) { return new PluginRenderers.Run(text, true, false, false, false); }

    @Test void literalUnicodeAndAggregateByteLimitsCannotBeBypassedWithManyBlocks() {
        var exact = run("😀".repeat(PluginRenderers.MAX_BYTES / 4));
        assertDoesNotThrow(() -> new PluginRenderers.Result(true, List.of(new PluginRenderers.Block(0, List.of(exact)))));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Result(true,
                List.of(new PluginRenderers.Block(0, List.of(exact)), new PluginRenderers.Block(0, List.of()))));
        assertThrows(IllegalArgumentException.class, () -> run("😀".repeat(PluginRenderers.MAX_BYTES / 4 + 1)));
        assertEquals("![literal](file:///private) <script>literal</script>", run("![literal](file:///private) <script>literal</script>").text());
        for (String invalid : List.of("a\nb", "a\rb", "\ud800", "\udfff", "\ufeff@block\ufeff", "\ufffc", "\0", "\u001b[0m")) {
            assertThrows(IllegalArgumentException.class, () -> run(invalid), invalid);
        }
        var maximumRuns = java.util.Collections.nCopies(128, run("x"));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Result(true,
                java.util.Collections.nCopies(9, new PluginRenderers.Block(0, maximumRuns))));
        var maximumText = run("x".repeat(PluginRenderers.MAX_BYTES));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Result(true,
                java.util.Collections.nCopies(256, new PluginRenderers.Block(0,
                        java.util.Collections.nCopies(128, maximumText)))));
    }

    @Test void declarationsAndOutputAreImmutableAndDeclineHasNoContent() {
        var provider = new PluginRenderers.Provider("preview", "Preview 😀", PluginRenderers.Kind.PREVIEW, -100);
        var list = new ArrayList<>(List.of(provider)); var catalog = new PluginRenderers.Catalog(list); list.clear();
        assertEquals(List.of(provider), catalog.providers());
        assertThrows(UnsupportedOperationException.class, () -> catalog.providers().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Catalog(List.of(provider, provider)));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Provider("../path", "Title", provider.kind(), 0));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Provider("id", "a\u202eb", provider.kind(), 0));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Provider("id", "Title", provider.kind(), 101));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Block(7, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderers.Result(false, List.of(new PluginRenderers.Block(0, List.of()))));
        assertDoesNotThrow(() -> new PluginRenderers.Result(true, List.of()));
    }

    @Test void signedRenderCapabilitiesRequireRevisionThreeWithoutChangingOldImplementors() throws Exception {
        String metadata = """
                {"id":"example.render","version":"1","apiVersion":1,"minimumApiRevision":3,
                "publisher":"example","entryPoint":"example.Render","permissions":["preview.render","document.read"]}
                """;
        assertTrue(PluginPackages.readManifest(metadata.getBytes(StandardCharsets.UTF_8)).permissions().contains("preview.render"));
        assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(metadata.replace(":3", ":2").getBytes(StandardCharsets.UTF_8)));
        try (Plugin old = new Plugin() {
            @Override public java.util.concurrent.CompletionStage<Void> activate(PluginContext context) { return java.util.concurrent.CompletableFuture.completedFuture(null); }
            @Override public void close() { }
        }) {
            assertTrue(old.renderers().providers().isEmpty());
            assertFalse(old.render(new PluginRenderers.Request("doc", 0, "id", PluginRenderers.Kind.PREVIEW, "Grüße 😀"))
                    .toCompletableFuture().join().handled());
        }
    }
}
