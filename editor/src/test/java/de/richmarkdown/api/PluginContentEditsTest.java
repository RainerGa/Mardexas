/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.plugins.*;
import java.io.ByteArrayInputStream;
import java.util.Base64;
import java.util.List;
import javafx.scene.text.FontWeight;
import javafx.scene.text.TextAlignment;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginContentEditsTest {
    private static final DocumentImageEdit.Pixels RED = new DocumentImageEdit.Pixels(1, 1, "/wAA/w==");
    private static Document styled() {
        var style = TextDecoration.builder().presets().fontWeight(FontWeight.BOLD).build();
        var paragraph = ParagraphDecoration.builder().presets().alignment(TextAlignment.CENTER).build();
        return new Document("abc\n", List.of(new DecorationModel(0, 4, style, paragraph), new DecorationModel(4, 0, style, paragraph)), 2);
    }
    @Test void linksPreserveTextStyleLayoutAndExplicitEmptyTail() {
        var source = styled();
        var linked = PluginContentEdits.links(source, new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(1, 3, "https://example.org"))));
        assertEquals(source.getText(), linked.getText()); assertEquals(source.getPageFormat(), linked.getPageFormat());
        assertEquals(source.getDecorations().getLast(), linked.getDecorations().getLast());
        for (var run : linked.getDecorations()) {
            var style = (TextDecoration) run.getDecoration();
            assertEquals(FontWeight.BOLD, style.getFontWeight());
            assertEquals(TextAlignment.CENTER, run.getParagraphDecoration().getAlignment());
            assertEquals(run.getStart() == 1 ? "https://example.org" : null, style.getURL());
        }
        var removed = PluginContentEdits.links(linked, new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(0, 4, ""))));
        assertTrue(removed.getDecorations().stream().allMatch(r -> r.getLength() == 0 || "".equals(((TextDecoration) r.getDecoration()).getURL())));
    }
    @Test void encodesExactPixelValuesAndEditsImageLinkWithoutChangingResourceOrLayout() throws Exception {
        var inserted = PluginContentEdits.image(styled(), new DocumentImageEdit("doc", 1, 1, 1, RED));
        var image = (ImageDecoration) inserted.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration();
        assertEquals("a\n" + image.getUrl() + "\nbc\n", inserted.getText());
        byte[] png = Base64.getDecoder().decode(image.getUrl().substring("data:image/png;base64,".length()));
        var decoded = javax.imageio.ImageIO.read(new ByteArrayInputStream(png));
        assertEquals(1, decoded.getWidth()); assertEquals(1, decoded.getHeight()); assertEquals(0xffff0000, decoded.getRGB(0, 0));
        var linked = PluginContentEdits.links(inserted, new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(2, 2 + image.getUrl().length(), "https://example.org"))));
        var link = (ImageDecoration) linked.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration();
        assertEquals(image.getUrl(), link.getUrl()); assertEquals("https://example.org", link.getLink());
        assertEquals(styled().getDecorations().getLast().getParagraphDecoration(), linked.getDecorations().getLast().getParagraphDecoration());
        var changed = PluginContentEdits.image(linked, new DocumentImageEdit("doc", 1, 2, 2 + image.getUrl().length(), new DocumentImageEdit.Pixels(1, 1, "AAD//w==")));
        var replacement = (ImageDecoration) changed.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration();
        assertEquals(link.getLink(), replacement.getLink());
    }
    @Test void replacesAndRemovesExactlyOneImageAndRetainsAdjacentStyleAndEmptyTail() {
        var source = styled();
        var inserted = PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 2, 2, RED));
        var original = inserted.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow();
        int end = original.getStart() + original.getLength();
        var blue = new DocumentImageEdit.Pixels(1, 1, "AAD//w==");
        var replaced = PluginContentEdits.image(inserted, new DocumentImageEdit("doc", 1, 3, end, blue));
        assertNotEquals(inserted.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration(),
                replaced.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration());
        var run = replaced.getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow();
        var removed = PluginContentEdits.image(replaced, new DocumentImageEdit("doc", 1, 3, 3 + run.getLength(), null));
        assertEquals("ab\n\nc\n", removed.getText()); assertEquals(0, removed.getDecorations().getLast().getLength());
        assertEquals(source.getDecorations().getLast().getParagraphDecoration(), removed.getDecorations().getLast().getParagraphDecoration());
        assertThrows(Exception.class, () -> PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 0, 1, RED)));
        assertThrows(Exception.class, () -> PluginContentEdits.image(inserted, new DocumentImageEdit("doc", 1, 1, 3, null)));
    }
    @Test void blocksRoundTripAsAtomicUnitsAndCannotReplaceArbitraryTextOrImages() {
        var inserted = PluginContentEdits.block(styled(), new DocumentBlockEdit("doc", 1, 1, 1, "@José"));
        assertEquals("a\ufeff@José\ufeffbc\n", inserted.getText());
        assertTrue(UnitBuffer.convertTextToUnits(inserted.getText()).getUnitList().stream().anyMatch(u -> u instanceof BlockUnit));
        var replaced = PluginContentEdits.block(inserted, new DocumentBlockEdit("doc", 1, 1, 8, "#Tag"));
        assertEquals("a\ufeff#Tag\ufeffbc\n", replaced.getText());
        var removed = PluginContentEdits.block(replaced, new DocumentBlockEdit("doc", 1, 1, 7, null));
        assertEquals(styled().getText(), removed.getText());
        assertThrows(Exception.class, () -> PluginContentEdits.block(inserted, new DocumentBlockEdit("doc", 1, 2, 7, null)));
        assertThrows(Exception.class, () -> PluginContentEdits.block(styled(), new DocumentBlockEdit("doc", 1, 0, 1, "@Name")));
        var image = PluginContentEdits.image(styled(), new DocumentImageEdit("doc", 1, 0, 0, RED));
        assertThrows(Exception.class, () -> PluginContentEdits.block(image, new DocumentBlockEdit("doc", 1, 0, 1, null)));
    }
    @Test void imageInsertionCannotSplitOrReuseTableParagraphMetadata() {
        var table = new DocumentTable(List.of(List.of(new DocumentTable.Cell("cell", DocumentTable.Alignment.LEFT))));
        var source = PluginTableEdits.apply(new Document(""), new DocumentTableEdit("doc", 1, 0, DocumentTableEdit.Operation.INSERT, table));
        assertThrows(IllegalArgumentException.class, () -> PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 1, 1, RED)));
        assertEquals("cell", source.getText());
    }
    @Test void allContentOperationsRejectSplitEmojiAndBlockBoundaries() {
        var source = new Document("a👨‍👩‍👧‍👦b");
        assertThrows(Exception.class, () -> PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 3, 3, RED)));
        assertThrows(Exception.class, () -> PluginContentEdits.block(source, new DocumentBlockEdit("doc", 1, 3, 3, "@Name")));
        assertThrows(Exception.class, () -> PluginContentEdits.links(source, new DocumentLinks("doc", 1, List.of(new DocumentLinks.Span(3, 12, "")))));
    }
    @Test void imageBudgetPreventsAccumulatingRenderingResourcesAndAllowsRemoval() {
        Document document = new Document("");
        for (int index = 0; index < 64; index++) document = PluginContentEdits.image(document, new DocumentImageEdit("doc", 1, 0, 0, RED));
        var full = document;
        assertThrows(Exception.class, () -> PluginContentEdits.image(full, new DocumentImageEdit("doc", 1, 0, 0, RED)));
        assertEquals(63, PluginContentEdits.image(full, new DocumentImageEdit("doc", 1, 0, full.getDecorations().getFirst().getLength(), null)).getDecorations().stream()
                .filter(r -> r.getDecoration() instanceof ImageDecoration).count());
    }
    @Test void aggregateImageLocationBudgetRejectsGrowthButAllowsRemovingAnOversizedExistingImage() {
        String location = "data:image/png;base64," + "A".repeat(8 * 1024 * 1024);
        var paragraph = ParagraphDecoration.builder().presets().build();
        var source = new Document(location, List.of(new DecorationModel(0, location.length(), new ImageDecoration(location), paragraph)), 0);
        assertThrows(IllegalArgumentException.class, () -> PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 0, 0, RED)));
        assertEquals("", PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 0, location.length(), null)).getText());
    }
    @Test void textTransactionsCannotCreateBlocksOrRemoveObjectsWithoutTheirIndependentRights() {
        var source = new Document("text");
        var encoded = new DocumentEdit("doc", 1, List.of(new TextEdit(0, 0, "\ufeff@Name\ufeff")));
        assertThrows(IllegalArgumentException.class, () -> PluginContentEdits.text(source, encoded, java.util.Set.of("document.edit", "document.blocks")));
        var block = PluginContentEdits.block(source, new DocumentBlockEdit("doc", 1, 0, 0, "@Name"));
        var removeBlock = new DocumentEdit("doc", 1, List.of(new TextEdit(0, 7, "")));
        assertThrows(SecurityException.class, () -> PluginContentEdits.text(block, removeBlock, java.util.Set.of("document.edit")));
        assertEquals("text", PluginContentEdits.text(block, removeBlock, java.util.Set.of("document.edit", "document.blocks")).getText());
        var image = PluginContentEdits.image(source, new DocumentImageEdit("doc", 1, 0, 0, RED));
        var removeImage = new DocumentEdit("doc", 1, List.of(new TextEdit(0, image.getDecorations().getFirst().getLength(), "")));
        assertThrows(SecurityException.class, () -> PluginContentEdits.text(image, removeImage, java.util.Set.of("document.edit")));
        assertEquals("\ntext", PluginContentEdits.text(image, removeImage, java.util.Set.of("document.edit", "document.images")).getText());
    }
    @Test void blockBudgetAllowsRemovalFromExistingLargeDocumentsAndRejectsFurtherGrowth() {
        var source = new Document("\ufeff@a\ufeff".repeat(1024));
        assertThrows(IllegalArgumentException.class, () -> PluginContentEdits.block(source, new DocumentBlockEdit("doc", 1, 0, 0, "@New")));
        assertEquals("\ufeff@a\ufeff".repeat(1023), PluginContentEdits.block(source, new DocumentBlockEdit("doc", 1, 0, 4, null)).getText());
    }
}
