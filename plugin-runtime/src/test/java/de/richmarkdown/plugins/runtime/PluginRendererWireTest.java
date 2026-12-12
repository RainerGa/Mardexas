/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.PluginRenderers;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginRendererWireTest {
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
