/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.DocumentObjects;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginDocumentObjectsTest {
    @Test void pagesMixedObjectsInExportedCoordinatesWithoutReturningImageSource() {
        String image = "file:/private/picture.png";
        String text = "ab\ufeff@Name\ufeff" + image + "tail";
        var pd = ParagraphDecoration.builder().presets().build();
        var linked = TextDecoration.builder().presets().url("https://example.org").build();
        var source = new Document(text, List.of(new DecorationModel(0, 9, linked, pd),
                new DecorationModel(9, image.length(), new ImageDecoration(image, 20, 30, "mailto:a@example.org"), pd),
                new DecorationModel(9 + image.length(), 4, TextDecoration.builder().presets().build(), pd)), 0);
        var first = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, 0, 2), true);
        assertEquals(List.of(DocumentObjects.Kind.LINK, DocumentObjects.Kind.BLOCK), first.entries().stream().map(DocumentObjects.Entry::kind).toList());
        assertEquals(9, first.nextStart()); assertTrue(first.hasMore()); assertTrue(first.readOnly());
        assertEquals("@Name", first.entries().getLast().value());
        var second = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, first.nextStart(), 2), true);
        assertFalse(second.hasMore()); assertEquals(text.length(), second.nextStart()); assertEquals(1, second.entries().size());
        var entry = second.entries().getFirst(); assertEquals(9, entry.start()); assertEquals(9 + image.length(), entry.end());
        assertEquals(20, entry.width()); assertEquals(30, entry.height()); assertEquals("mailto:a@example.org", entry.link());
        assertEquals("", entry.value()); assertFalse(entry.toString().contains(image));
        assertTrue(PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, 10, 64), false).entries().isEmpty());
    }
    @Test void truncatesLegacyLabelsWithoutSplittingSurrogatePairsAndDoesNotResolveResources() {
        String target = "x".repeat(511) + "😀" + "tail";
        String block = "@" + "a".repeat(600);
        String text = "\ufeff" + block + "\ufeff";
        var source = new Document(text, List.of(new DecorationModel(0, text.length(),
                TextDecoration.builder().presets().url(target).build(), ParagraphDecoration.builder().presets().build())), 0);
        var entry = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, 0, 1), false).entries().getFirst();
        assertEquals(512, entry.value().length()); assertTrue(entry.valueTruncated());
        assertEquals(511, entry.link().length()); assertTrue(entry.linkTruncated());
    }
    @Test void paginatesMoreThanOnePageAndHandlesEmptyAndPlainDocuments() {
        String text = "\ufeff@a\ufeff".repeat(130);
        var source = new Document(text);
        var first = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, 0, 64), false);
        var second = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, first.nextStart(), 64), false);
        var third = PluginDocumentObjects.read(source, new DocumentObjects.Query("doc", 1, second.nextStart(), 64), false);
        assertEquals(64, first.entries().size()); assertEquals(64, second.entries().size()); assertEquals(2, third.entries().size());
        assertTrue(first.hasMore()); assertTrue(second.hasMore()); assertFalse(third.hasMore());
        for (String plain : List.of("", "plain😀")) {
            var page = PluginDocumentObjects.read(new Document(plain), new DocumentObjects.Query("doc", 1, 0, 64), false);
            assertTrue(page.entries().isEmpty()); assertEquals(plain.length(), page.nextStart()); assertFalse(page.hasMore());
        }
    }
}
