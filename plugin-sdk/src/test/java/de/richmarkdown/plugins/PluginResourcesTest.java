/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginResourcesTest {
    static PluginResources.Export request(String document, int length) {
        var model = new PluginModelExport.Model("x", List.of(new PluginModelExport.Run(0, 1, null,
                new PluginModelExport.Image("resource:r0", 1, 1, null), null)), 0,
                new PluginModelExport.Page("A4", "PORTRAIT", 1, 1, 1, 1), List.of());
        var source = new PluginFieldModelExport.Request(new PluginModelExport.Request(document, 3, "literal", model), List.of());
        return new PluginResources.Export(source, "export-1", List.of(new PluginResources.Resource("r0", 0, "image/png", length, null)));
    }
    @Test void metadataIsImmutableCompleteAndBounded() {
        var request = request("doc", PluginResources.MAX_TOTAL_BYTES);
        var mutable = new ArrayList<>(request.resources());
        var copy = new PluginResources.Export(request.source(), request.exportId(), mutable); mutable.clear();
        assertEquals(1, copy.resources().size());
        assertThrows(UnsupportedOperationException.class, () -> copy.resources().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Export(request.source(), "../bad", copy.resources()));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Export(request.source(), "e", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Export(request.source(), "e", List.of(copy.resources().getFirst(), copy.resources().getFirst())));
        assertThrows(IllegalArgumentException.class, () -> request("doc", PluginResources.MAX_TOTAL_BYTES + 1));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Resource("r0", 0, "text/html", 1, null));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Resource("r0", 0, "image/png", 1, "\ud800"));
    }
    @Test void referenceLengthAndResourceOrderAreCheckedBeforeExport() {
        var source = request("doc", 1).source();
        String reference = "ü".repeat(4096);
        var resource = new PluginResources.Resource("r0", 0, "image/png", 1, reference);
        var export = new PluginResources.Export(source, "e", List.of(resource));
        assertEquals(reference, export.resources().getFirst().reference());
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Resource("r0", 0, "image/png", 1, reference + "a"));
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Export(source, "e", List.of(resource, resource)));
        var missing = new PluginResources.Resource("r1", 1, "image/png", 1, null);
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Export(source, "e", List.of(resource, missing)));
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Resource("r0", -1, "image/png", 1, null));
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Resource("r0", 0, "image/png", 0, null));
        assertThrows(IllegalArgumentException.class,
                () -> new PluginResources.Resource(null, 0, "image/png", 1, null));
    }

    @Test void chunkLimitsApplyToBothTheRequestedRangeAndTheActualPayload() {
        int limit = PluginResources.MAX_TOTAL_BYTES;
        var read = new PluginResources.Read("doc", 3, "e", "r0", 0, 0);
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Read("doc", 3, "e", "r0", limit + 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Read("doc", 3, "e", "r0", 0, -1));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(read, 0, "image/png", ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(read, limit + 1, "image/png", ""));
        String oversized = "A".repeat(((PluginResources.MAX_CHUNK_BYTES + 2) / 3) * 4 + 1);
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(read, 1, "image/png", oversized));
        assertEquals("", new PluginResources.Chunk(read, limit, "image/png", "").data());
    }

    @Test void byteRangesAndCanonicalChunksDoNotUseDocumentCharacterPositions() {
        var read = new PluginResources.Read("doc", 3, "e", "r0", 1, 4);
        assertEquals("/wA=", new PluginResources.Chunk(read, 3, "image/png", "/wA=").data());
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(read, 3, "image/png", "/wA"));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(read, 3, "image/png", "/w=="));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Read("doc", 3, "e", "r0", -1, 4));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Read("doc", 3, "e", "r0", 0, PluginResources.MAX_CHUNK_BYTES + 1));
        assertDoesNotThrow(() -> new PluginResources.Chunk(new PluginResources.Read("doc", 3, "e", "r0", 3, 5), 3, "image/png", ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginResources.Chunk(new PluginResources.Read("doc", 3, "e", "r0", 4, 0), 3, "image/png", ""));
    }
    @Test void signedRevisionSevenAndBothMetadataGrantsAreMandatory() throws Exception {
        String metadata = "{\"id\":\"example.assets\",\"version\":\"1\",\"apiVersion\":1,\"publisher\":\"test\",\"entryPoint\":\"example.Assets\",\"permissions\":[\"content.model\",\"content.fields\",\"content.resources\"],\"minimumApiRevision\":";
        for (int revision = 1; revision <= 6; revision++) {
            byte[] bytes = (metadata + revision + "}").getBytes(StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(bytes));
        }
        assertTrue(PluginPackages.readManifest((metadata + "7}").getBytes(StandardCharsets.UTF_8)).permissions().contains("content.resources"));
        for (String grant : List.of("content.model", "content.fields")) {
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest((metadata + "7}").replace("\"" + grant + "\",", "").getBytes(StandardCharsets.UTF_8)));
        }
    }
}
