/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginModelExport;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginModelWireTest {
    static PluginModelExport.Request request(String document) {
        var paragraph = new PluginModelExport.Paragraph(1, "JUSTIFY", 2, 3, 4, 5, 2, "NUMBERED_LIST", 4, true, false,
                new PluginModelExport.Table(1, 1, List.of(List.of("CENTER"))));
        var style = new PluginModelExport.Text("red", "transparent", "Serif", 19.25, "ITALIC", "LIGHT", true, false, "https://example.org", "java");
        var model = new PluginModelExport.Model("A😀", List.of(new PluginModelExport.Run(0, 3, style, null, paragraph),
                new PluginModelExport.Run(3, 0, null, new PluginModelExport.Image("file:///literal-only", -1, 2, null), null)),
                3, new PluginModelExport.Page("A4", "LANDSCAPE", 11, 22, 33, 44),
                List.of(new PluginModelExport.HeaderFooter("FOOTER", "RIGHT_PAGES", "日本語", 3, 4)));
        return new PluginModelExport.Request(document, 7, "literal", model);
    }
    static de.richmarkdown.plugins.PluginFieldModelExport.Request fieldRequest(String document) {
        return new de.richmarkdown.plugins.PluginFieldModelExport.Request(request(document), List.of(
                new de.richmarkdown.plugins.PluginFieldModelExport.Field(0, "VARIABLE", "日本語", null, null, "literal 😀")));
    }
    static de.richmarkdown.plugins.PluginResources.Export resourceRequest(String document) {
        var original = fieldRequest(document); var model = original.source().model();
        var runs = new java.util.ArrayList<>(model.runs()); var image = runs.getLast();
        runs.set(runs.size()-1, new PluginModelExport.Run(image.start(), image.length(), null,
                new PluginModelExport.Image("resource:r1", 1, 1, null), image.paragraph()));
        return new de.richmarkdown.plugins.PluginResources.Export(new de.richmarkdown.plugins.PluginFieldModelExport.Request(
                new PluginModelExport.Request(document, 7, "literal", new PluginModelExport.Model(model.rawText(), runs,
                        model.caretPosition(), model.page(), model.headersFooters())), original.fields()), "export-1",
                List.of(new de.richmarkdown.plugins.PluginResources.Resource("r1", 1, "image/png", 3, "literal.png")));
    }
    @Test void resourcesRoundTripOnlyThroughStrictValidatingConstructors() throws Exception {
        var request = resourceRequest("doc"); var wire = PluginWire.JSON.toJsonTree(request);
        assertEquals(request, PluginResourceWire.export(wire));
        for (String invalid : List.of(wire.toString().replace("\"length\":3", "\"length\":\"3\""),
                wire.toString().replace("\"runIndex\":1", "\"runIndex\":0"),
                wire.toString().replace("\"reference\":\"literal.png\"", "\"reference\":false"),
                wire.toString().replace("\"exportId\":", "\"path\":\"/private\",\"exportId\":"))) {
            assertNotEquals(wire.toString(), invalid);
            assertThrows(Exception.class, () -> PluginResourceWire.export(com.google.gson.JsonParser.parseString(invalid)));
        }
        var read = new de.richmarkdown.plugins.PluginResources.Read("doc", 7, "export-1", "r1", 0, 3);
        var chunk = new de.richmarkdown.plugins.PluginResources.Chunk(read, 3, "image/png", "AQID");
        assertEquals(chunk, PluginResourceWire.chunk(PluginWire.JSON.toJsonTree(chunk)));
        assertThrows(Exception.class, () -> PluginResourceWire.read(com.google.gson.JsonParser.parseString(
                PluginWire.JSON.toJson(read).replace("\"offset\":0", "\"offset\":0.0"))));
    }

    @Test void supplementalFieldsRoundTripAndRejectUnknownCoercedOrOutOfScopeData() throws Exception {
        var original = fieldRequest("doc"); var wire = PluginWire.JSON.toJsonTree(original);
        assertEquals(original, PluginModelWire.fieldRequest(wire));
        for (String invalid : List.of(
                wire.toString().replace("\"runIndex\":0", "\"runIndex\":\"0\""),
                wire.toString().replace("\"runIndex\":0", "\"runIndex\":1"),
                wire.toString().replace("\"type\":\"VARIABLE\"", "\"type\":\"USER_NAME\""),
                wire.toString().replace("\"fields\":[{", "\"fields\":[{\"execute\":true,"),
                wire.toString().replace("\"pattern\":null", "\"pattern\":false"),
                wire.toString().replace("\"fields\":[", "\"path\":\"/private\",\"fields\":["))) {
            assertNotEquals(wire.toString(), invalid);
            assertThrows(Exception.class, () -> PluginModelWire.fieldRequest(com.google.gson.JsonParser.parseString(invalid)));
        }
    }

    @Test void completeModelRoundTripsAndEveryNestedLayerRejectsCoercedOrUnknownFields() throws Exception {
        var original = request("doc"); var wire = PluginWire.JSON.toJsonTree(original);
        assertEquals(original, PluginWire.modelRequest(wire));
        for (String invalid : List.of(
                wire.toString().replace("\"fontSize\":19.25", "\"fontSize\":\"19.25\""),
                wire.toString().replace("\"width\":-1", "\"width\":1.5"),
                wire.toString().replace("\"strikethrough\":true", "\"strikethrough\":\"true\""),
                wire.toString().replace("\"scope\":\"RIGHT_PAGES\"", "\"scope\":\"RIGHT_PAGES\",\"execute\":\"bad\""),
                wire.toString().replace("\"columns\":1", "\"columns\":64"),
                wire.toString().replace("\"caretPosition\":3", "\"caretPosition\":2"),
                wire.toString().replace("\"page\":{", "\"page\":{\"css\":\"x\","))) {
            assertNotEquals(wire.toString(), invalid);
            assertThrows(Exception.class, () -> PluginWire.modelRequest(com.google.gson.JsonParser.parseString(invalid)));
        }
        assertEquals(new PluginModelExport.Content("/wA="), PluginWire.modelContent(PluginWire.JSON.toJsonTree(new PluginModelExport.Content("/wA="))));
        assertThrows(Exception.class, () -> PluginWire.modelContent(com.google.gson.JsonParser.parseString("{\"data\":42}")));
        assertThrows(Exception.class, () -> PluginWire.modelContent(com.google.gson.JsonParser.parseString("{\"data\":\"/wA=\",\"path\":\"/tmp/x\"}")));
    }
}
