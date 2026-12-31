/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.PluginRenderers;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginRendererWireTest {
    @Test void renderingBudgetsApplyToTheCatalogEachBlockAndTheEntireResponse() {
        var catalog = new com.google.gson.JsonObject();
        catalog.add("providers", PluginWire.JSON.toJsonTree(java.util.Collections.nCopies(17, null)));
        assertThrows(java.io.IOException.class, () -> PluginWire.renderers(catalog));
        var response = new com.google.gson.JsonObject();
        response.addProperty("handled", true);
        response.add("blocks", PluginWire.JSON.toJsonTree(java.util.Collections.nCopies(257, null)));
        assertThrows(java.io.IOException.class, () -> PluginWire.renderResult(response));
        var run = new PluginRenderers.Run("x", false, false, false, false);
        var block = new PluginRenderers.Block(0, java.util.Collections.nCopies(128, run));
        var blocks = new com.google.gson.JsonArray();
        response.add("blocks", blocks);
        for (int i = 0; i < 8; i++) blocks.add(PluginWire.JSON.toJsonTree(block));
        assertDoesNotThrow(() -> PluginWire.renderResult(response));
        blocks.add(PluginWire.JSON.toJsonTree(new PluginRenderers.Block(0, List.of(run))));
        assertThrows(java.io.IOException.class, () -> PluginWire.renderResult(response));
        blocks.remove(8);
        blocks.get(0).getAsJsonObject().getAsJsonArray("runs").add(PluginWire.JSON.toJsonTree(run));
        assertThrows(java.io.IOException.class, () -> PluginWire.renderResult(response));
    }

    @Test void strictRenderingFramesRoundTripWithoutTypeCoercionOrUnknownFields() throws Exception {
        var result = new PluginRenderers.Result(true, List.of(new PluginRenderers.Block(1,
                List.of(new PluginRenderers.Run("Grüße 😀 ![literal](file:///x)", true, false, false, true)))));
        assertEquals(result, PluginWire.renderResult(PluginWire.JSON.toJsonTree(result)));
        String valid = PluginWire.JSON.toJson(result);
        for (String invalid : List.of(valid.replace("\"handled\":true", "\"handled\":\"true\""),
                valid.replace("\"heading\":1", "\"heading\":1.0"), valid.replace("\"bold\":true", "\"bold\":1"),
                valid.replace("\"code\":true", "\"code\":true,\"url\":\"file:///x\""),
                valid.replace("\"heading\":1", "\"heading\":7"), valid.replace("\"italic\":false", "\"italic\":null"))) {
            assertThrows(Exception.class, () -> PluginWire.renderResult(JsonParser.parseString(invalid)), invalid);
        }
        var request = new PluginRenderers.Request("doc", 42, "provider", PluginRenderers.Kind.PRINT, "# Title");
        assertEquals(request, PluginWire.renderRequest(PluginWire.JSON.toJsonTree(request)));
        assertThrows(Exception.class, () -> PluginWire.renderRequest(JsonParser.parseString(PluginWire.JSON.toJson(request).replace("\"revision\":42", "\"revision\":4.2e1"))));
    }

    @Test void catalogRejectsDuplicateIdentityUnknownKindsAndCoercedPriorities() throws Exception {
        var catalog = new PluginRenderers.Catalog(List.of(new PluginRenderers.Provider("preview", "Preview", PluginRenderers.Kind.PREVIEW, 10)));
        assertEquals(catalog, PluginWire.renderers(PluginWire.JSON.toJsonTree(catalog)));
        for (String token : List.of("\"10\"", "10.0", "1e1", "101", "null", "true")) {
            assertThrows(Exception.class, () -> PluginWire.renderers(JsonParser.parseString(PluginWire.JSON.toJson(catalog)
                    .replace("\"priority\":10", "\"priority\":" + token))));
        }
        assertThrows(Exception.class, () -> PluginWire.renderers(JsonParser.parseString("{\"providers\":[] ,\"html\":\"x\"}")));
    }
}
