/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.DocumentParagraphFormatting;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginParagraphWireTest {
    private final DocumentParagraphFormatting request = new DocumentParagraphFormatting("doc", 3, List.of(
            new DocumentParagraphFormatting.Span(0, 4, new DocumentParagraphFormatting.Style(2,
                    DocumentParagraphFormatting.Alignment.CENTER, DocumentParagraphFormatting.ListStyle.NUMBERED,
                    1, 4, 8.0, new DocumentParagraphFormatting.Insets(1, 2, 3, 4), true, false))));

    @Test void roundTripsStrictTypedParagraphs() throws Exception {
        assertEquals(request, PluginWire.paragraphFormatting(PluginWire.JSON.toJsonTree(request)));
    }

    @Test void rejectsCoercionsUnknownEnumsExtraFieldsAndOversizedRanges() {
        for (String attack : List.of("identity", "revision", "index", "heading", "alignment", "list", "indentation",
                "start", "spacing", "inset", "insetType", "insetExtra", "flag", "extra", "missing", "empty", "count")) {
            var json = PluginWire.JSON.toJsonTree(request).getAsJsonObject();
            var spans = json.getAsJsonArray("spans");
            var span = spans.get(0).getAsJsonObject(); var style = span.getAsJsonObject("style");
            switch (attack) {
                case "identity" -> json.addProperty("documentId", 3);
                case "revision" -> json.addProperty("revision", "3");
                case "index" -> span.addProperty("end", 4.5);
                case "heading" -> style.addProperty("headingLevel", "2");
                case "alignment" -> style.addProperty("alignment", "UNKNOWN");
                case "list" -> style.addProperty("listStyle", "UNKNOWN");
                case "indentation" -> style.addProperty("indentation", 17);
                case "start" -> style.addProperty("startNumber", -1);
                case "spacing" -> style.addProperty("spacing", "8");
                case "inset" -> style.getAsJsonObject("insets").addProperty("top", 257);
                case "insetType" -> style.getAsJsonObject("insets").addProperty("top", true);
                case "insetExtra" -> style.getAsJsonObject("insets").addProperty("path", "file:/secret");
                case "flag" -> style.addProperty("pageBreakBefore", "true");
                case "extra" -> style.addProperty("css", "url(file:/secret)");
                case "missing" -> style.remove("headingLevel");
                case "empty" -> spans.remove(0);
                case "count" -> { for (int i = 0; i < 1000; i++) spans.add(span.deepCopy()); }
                default -> throw new AssertionError(attack);
            }
            assertThrows(Exception.class, () -> PluginWire.paragraphFormatting(json), attack);
        }
    }
}
