/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.PluginStreamExport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginStreamWireTest {
    @Test void outputWireRejectsCoercedNumbersUnknownFieldsAndInvalidData() throws Exception {
        var write = new PluginStreamExport.Write("doc", 3, "e", 0, "AQID");
        assertEquals(write, PluginResourceWire.write(PluginWire.JSON.toJsonTree(write)));
        for (String invalid : new String[]{"\"0\"", "0.0", "false", "-1", "null"}) {
            var object = PluginWire.JSON.toJsonTree(write).getAsJsonObject(); object.add("offset", JsonParser.parseString(invalid));
            assertThrows(Exception.class, () -> PluginResourceWire.write(object));
        }
        var object = PluginWire.JSON.toJsonTree(write).getAsJsonObject(); object.addProperty("path", "/tmp/private");
        assertThrows(Exception.class, () -> PluginResourceWire.write(object));
        var result = new PluginStreamExport.Result(3, "a".repeat(64));
        assertEquals(result, PluginResourceWire.result(PluginWire.JSON.toJsonTree(result)));
        assertThrows(Exception.class, () -> PluginResourceWire.result(JsonParser.parseString("{\"length\":\"3\",\"sha256\":\"" + "a".repeat(64) + "\"}")));
    }
}
