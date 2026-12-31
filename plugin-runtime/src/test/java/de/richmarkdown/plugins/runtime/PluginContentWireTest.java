/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginContentWireTest {
    @Test void linkSpansRequireAtLeastOneAndAtMostOneThousandEntries() {
        var links = new com.google.gson.JsonObject();
        links.addProperty("documentId", "doc");
        links.addProperty("revision", 2);
        var spans = new com.google.gson.JsonArray();
        links.add("spans", spans);
        assertThrows(java.io.IOException.class, () -> PluginWire.links(links));
        for (int i = 0; i < 1000; i++) {
            spans.add(PluginWire.JSON.toJsonTree(new DocumentLinks.Span(i, i + 1, "")));
        }
        assertEquals(1000, assertDoesNotThrow(() -> PluginWire.links(links)).spans().size());
        spans.add(com.google.gson.JsonNull.INSTANCE);
        assertThrows(java.io.IOException.class, () -> PluginWire.links(links));
    }

    @Test void roundTripsLinksImagesAndBlocksIncludingRemoval() throws Exception {
        var links = new DocumentLinks("doc", 2, List.of(new DocumentLinks.Span(0, 1, "https://example.org")));
        assertEquals(links, PluginWire.links(PluginWire.JSON.toJsonTree(links)));
        for (var pixels : new DocumentImageEdit.Pixels[]{new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), null}) {
            var image = new DocumentImageEdit("doc", 2, 0, 1, pixels);
            assertEquals(image, PluginWire.imageEdit(PluginWire.JSON.toJsonTree(image)));
        }
        for (String content : new String[]{"@name", null}) {
            var block = new DocumentBlockEdit("doc", 2, 0, 1, content);
            assertEquals(block, PluginWire.blockEdit(PluginWire.JSON.toJsonTree(block)));
        }
    }
    @Test void deniesNestedImageCoercionsPathsDimensionsAndUnexpectedFields() {
        for (String attack : List.of("width", "height", "path", "rgba", "revision", "extra", "dimension")) {
            var image = PluginWire.JSON.toJsonTree(new DocumentImageEdit("doc", 2, 0, 0, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="))).getAsJsonObject();
            var pixels = image.getAsJsonObject("image");
            switch (attack) {
                case "width" -> pixels.addProperty("width", "1");
                case "height" -> pixels.addProperty("height", 1.5);
                case "path" -> pixels.addProperty("url", "file:/secret");
                case "rgba" -> pixels.addProperty("rgba", false);
                case "revision" -> image.addProperty("revision", true);
                case "extra" -> image.addProperty("script", "exec");
                case "dimension" -> pixels.addProperty("width", 4097);
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.imageEdit(image), attack);
        }
    }
    @Test void deniesLinkCoercionsAndBlockPayloadInjection() {
        var links = PluginWire.JSON.toJsonTree(new DocumentLinks("doc", 2, List.of(new DocumentLinks.Span(0, 1, "")))).getAsJsonObject();
        links.getAsJsonArray("spans").get(0).getAsJsonObject().addProperty("target", true);
        assertThrows(Exception.class, () -> PluginWire.links(links));
        var block = PluginWire.JSON.toJsonTree(new DocumentBlockEdit("doc", 2, 0, 0, "@name")).getAsJsonObject();
        block.addProperty("renderer", "java.lang.Runtime");
        assertThrows(Exception.class, () -> PluginWire.blockEdit(block));
    }
}
