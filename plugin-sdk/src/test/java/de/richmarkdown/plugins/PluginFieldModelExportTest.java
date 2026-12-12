/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginFieldModelExportTest {
    private static PluginModelExport.Request source(String raw) {
        return new PluginModelExport.Request("doc", 3, "literal", new PluginModelExport.Model(raw,
                List.of(new PluginModelExport.Run(0, raw.length(), new PluginModelExport.Text(null, null, null, 12, null, null, false, false, null, null), null, null),
                        new PluginModelExport.Run(raw.length(), 0, null, new PluginModelExport.Image("x", 1, 1, null), null)),
                0, new PluginModelExport.Page("A4", "PORTRAIT", 1, 1, 1, 1), List.of()));
    }
    @Test void literalConfigurationIsImmutableAndCannotReferToAnImageOrDuplicateRun() {
        var date = new PluginFieldModelExport.Field(0, "DATE", "日本語 😀", "yyyy-MM-dd 'literal'", "de-DE", null);
        var fields = new ArrayList<>(List.of(date));
        var request = new PluginFieldModelExport.Request(source("date"), fields); fields.clear();
        assertEquals(List.of(date), request.fields());
        assertThrows(UnsupportedOperationException.class, () -> request.fields().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Request(source("date"), List.of(date, date)));
        for (int index : List.of(1, 2)) assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Request(source("date"),
                List.of(new PluginFieldModelExport.Field(index, "USER_NAME", "user", null, null, null))));
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Field(0, "USER_NAME", "user", null, null, "implicit user"));
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Field(0, "DATE", "date", null, null, null));
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Field(0, "VARIABLE", "v", "unexpected", null, "stored"));
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Field(0, "EXECUTE", "x", null, null, null));
    }
    @Test void fieldStringsShareTheBaseModelBudgetAndMustBeValidUnicode() {
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Request(source("x".repeat(65530)),
                List.of(new PluginFieldModelExport.Field(0, "VARIABLE", "name", null, null, "😀"))));
        assertThrows(IllegalArgumentException.class, () -> new PluginFieldModelExport.Request(source("x"),
                List.of(new PluginFieldModelExport.Field(0, "VARIABLE", "name", null, null, "\ud800"))));
        assertDoesNotThrow(() -> new PluginFieldModelExport.Request(source("x"),
                List.of(new PluginFieldModelExport.Field(0, "VARIABLE", null, null, null, null))));
    }
    @Test void fieldPermissionRequiresSignedRevisionSixAndTheModelGrant() throws Exception {
        String metadata = "{\"id\":\"example.fields\",\"version\":\"1\",\"apiVersion\":1,\"publisher\":\"test\",\"entryPoint\":\"example.Fields\",\"permissions\":[\"content.model\",\"content.fields\"],\"minimumApiRevision\":";
        for (int revision = 1; revision <= 5; revision++) {
            byte[] bytes = (metadata + revision + "}").getBytes(StandardCharsets.UTF_8);
            assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(bytes));
        }
        assertTrue(PluginPackages.readManifest((metadata + "6}").getBytes(StandardCharsets.UTF_8)).permissions().contains("content.fields"));
        assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest((metadata + "6}").replace("\"content.model\",", "").getBytes(StandardCharsets.UTF_8)));
    }
}
