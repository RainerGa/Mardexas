/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.PluginSourceExport;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginSourceWireTest {
    @Test void exactDescriptorsRangesAndChunksRejectCoercionUnknownFieldsAndMalformedData() throws Exception {
        var descriptor = new PluginSourceExport.Export("doc", 7, "literal", "export", 3, "a".repeat(64), List.of());
        assertEquals(descriptor, PluginSourceWire.export(PluginWire.JSON.toJsonTree(descriptor)));
        var read = new PluginSourceExport.Read("doc", 7, "export", 0, 3);
        var chunk = new PluginSourceExport.Chunk(read, 3, "AQID");
        assertEquals(chunk, PluginSourceWire.chunk(PluginWire.JSON.toJsonTree(chunk)));
        for (String invalid : List.of("\"3\"", "3.0", "3e0", "false", "-1", "null")) {
            var object = PluginWire.JSON.toJsonTree(descriptor).getAsJsonObject(); object.add("length", JsonParser.parseString(invalid));
            assertThrows(Exception.class, () -> PluginSourceWire.export(object));
            var range = PluginWire.JSON.toJsonTree(read).getAsJsonObject(); range.add("offset", JsonParser.parseString(invalid));
            assertThrows(Exception.class, () -> PluginSourceWire.read(range));
        }
        var object = PluginWire.JSON.toJsonTree(descriptor).getAsJsonObject(); object.addProperty("path", "/etc/private");
        assertThrows(Exception.class, () -> PluginSourceWire.export(object));
        var encoded = PluginWire.JSON.toJsonTree(chunk).getAsJsonObject(); encoded.addProperty("data", "AQI");
        assertThrows(Exception.class, () -> PluginSourceWire.chunk(encoded));
    }
}
