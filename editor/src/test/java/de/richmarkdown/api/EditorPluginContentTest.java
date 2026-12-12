/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.markdown.MarkdownParser;
import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.DialogPane;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.paint.Color;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginContentTest {
    private Stage stage;
    private MarkdownEditor editor;
    private EditorPluginSession session;
    private static final DocumentImageEdit.Pixels RED = new DocumentImageEdit.Pixels(1, 1, "/wAA/w==");
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); stage = new Stage(); stage.setScene(new Scene(editor.getControl(), 800, 600)); stage.show();
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            editor.setMarkdown("Hello **world**");
            session = new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.links", "document.images", "document.blocks", "document.history"));
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }
    private DocumentSnapshot read() { return session.readDocument(session.documentId()).toCompletableFuture().join(); }
    private Document document() { return FxTestUtil.callAndWait(editor::getDocumentSnapshot); }
    private void history(DocumentCommand.Kind kind) {
        var state = read(); assertTrue(session.executeDocumentCommand(new DocumentCommand(state.documentId(), state.revision(), kind, 0, 0))
                .toCompletableFuture().join().performed());
    }
    private void image(int start, int end, DocumentImageEdit.Pixels pixels) {
        var state = read(); session.applyImageEdit(new DocumentImageEdit(state.documentId(), state.revision(), start, end, pixels)).toCompletableFuture().join();
    }
    private void block(int start, int end, String content) {
        var state = read(); session.applyBlockEdit(new DocumentBlockEdit(state.documentId(), state.revision(), start, end, content)).toCompletableFuture().join();
    }
    @Test void linksUseOneUndoTransactionPreserveBoldAndRemoveWithoutChangingText() {
        var before = read();
        session.applyLinks(new DocumentLinks(before.documentId(), before.revision(), List.of(new DocumentLinks.Span(6, 11, "https://example.org"))))
                .toCompletableFuture().join();
        assertEquals(before.text(), read().text());
        assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("https://example.org"));
        assertTrue(document().getDecorations().stream().filter(r -> r.getDecoration() instanceof TextDecoration t && "https://example.org".equals(t.getURL()))
                .allMatch(r -> ((TextDecoration) r.getDecoration()).getFontWeight() == javafx.scene.text.FontWeight.BOLD));
        history(DocumentCommand.Kind.UNDO);
        assertFalse(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("https://example.org"));
        history(DocumentCommand.Kind.REDO);
        var current = read();
        session.applyLinks(new DocumentLinks(current.documentId(), current.revision(), List.of(new DocumentLinks.Span(6, 11, "")))).toCompletableFuture().join();
        assertFalse(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("https://example.org"));
        assertTrue(FxTestUtil.callAndWait(editor::getMarkdownSource).contains("**world**"));
    }
    @Test void imagesRenderActualPixelsSurviveMarkdownAndSupportNativeUndoRedoReplacementAndRemoval() {
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("")));
        image(0, 0, RED);
        var decoration = (ImageDecoration) document().getDecorations().getFirst().getDecoration();
        assertEquals(decoration.getUrl(), read().text());
        FxTestUtil.runAndWait(() -> {
            var rendered = new Image(decoration.getUrl(), false);
            assertFalse(rendered.isError()); assertEquals(Color.RED, rendered.getPixelReader().getColor(0, 0));
        });
        String markdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        var roundTrip = new MarkdownParser().parseInto(markdown);
        assertTrue(roundTrip.getDecorations().getFirst().getDecoration() instanceof ImageDecoration);
        assertEquals(decoration.getUrl(), ((ImageDecoration) roundTrip.getDecorations().getFirst().getDecoration()).getUrl());
        history(DocumentCommand.Kind.UNDO); assertEquals("", read().text());
        history(DocumentCommand.Kind.REDO); assertEquals(decoration.getUrl(), read().text());
        var state = read();
        session.applyLinks(new DocumentLinks(state.documentId(), state.revision(), List.of(new DocumentLinks.Span(0, state.text().length(), "https://example.org"))))
                .toCompletableFuture().join();
        assertEquals("https://example.org", ((ImageDecoration) document().getDecorations().getFirst().getDecoration()).getLink());
        String linkedMarkdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        assertEquals("https://example.org", ((ImageDecoration) new MarkdownParser().parseInto(linkedMarkdown).getDecorations().getFirst().getDecoration()).getLink());
        state = read();
        session.applyLinks(new DocumentLinks(state.documentId(), state.revision(), List.of(new DocumentLinks.Span(0, state.text().length(), ""))))
                .toCompletableFuture().join();
        assertNull(((ImageDecoration) document().getDecorations().getFirst().getDecoration()).getLink());
        assertTrue(new MarkdownParser().parseInto(FxTestUtil.callAndWait(editor::getMarkdownSource)).getDecorations().getFirst().getDecoration() instanceof ImageDecoration);
        history(DocumentCommand.Kind.UNDO);
        history(DocumentCommand.Kind.UNDO);
        image(0, read().text().length(), new DocumentImageEdit.Pixels(1, 1, "AAD//w=="));
        assertNotEquals(decoration.getUrl(), ((ImageDecoration) document().getDecorations().getFirst().getDecoration()).getUrl());
        String blue = read().text();
        image(0, blue.length(), null); assertEquals("", read().text());
        history(DocumentCommand.Kind.UNDO); assertEquals(blue, read().text());
    }
    @Test void insertingImagesSeparatesParagraphsAndRetainsSurroundingTextAndMarkdown() {
        image(5, 5, RED);
        var image = (ImageDecoration) document().getDecorations().stream().filter(r -> r.getDecoration() instanceof ImageDecoration).findFirst().orElseThrow().getDecoration();
        assertEquals("Hello\n" + image.getUrl() + "\n world", read().text());
        String markdown = FxTestUtil.callAndWait(editor::getMarkdownSource);
        assertTrue(markdown.contains("Hello")); assertTrue(markdown.contains("data:image/png;base64,")); assertTrue(markdown.contains("world"));
        assertTrue(new MarkdownParser().parseInto(markdown).getDecorations().stream().anyMatch(r -> r.getDecoration() instanceof ImageDecoration));
    }
    @Test void blocksUseNativeAtomicUnitsAndSupportReplacementRemovalAndHistory() {
        block(5, 5, "@Name");
        assertEquals("Hello\ufeff@Name\ufeff world", read().text());
        var units = UnitBuffer.convertTextToUnits(read().text()).getUnitList();
        assertTrue(units.stream().anyMatch(u -> u instanceof BlockUnit));
        history(DocumentCommand.Kind.UNDO); assertEquals("Hello world", read().text());
        history(DocumentCommand.Kind.REDO);
        block(5, 12, "#Tag"); assertEquals("Hello\ufeff#Tag\ufeff world", read().text());
        block(5, 11, null); assertEquals("Hello world", read().text());
        history(DocumentCommand.Kind.UNDO); assertEquals("Hello\ufeff#Tag\ufeff world", read().text());
    }
    @Test void contentRightsAreIndependentAndReadonlyForeignStaleAndRevokedRequestsFail() {
        var limited = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.format")));
        try {
            var state = limited.readDocument(limited.documentId()).toCompletableFuture().join();
            assertThrows(Exception.class, () -> limited.applyLinks(new DocumentLinks(state.documentId(), state.revision(), List.of(new DocumentLinks.Span(0, 1, "")))).toCompletableFuture().join());
            assertThrows(Exception.class, () -> limited.applyImageEdit(new DocumentImageEdit(state.documentId(), state.revision(), 0, 0, RED)).toCompletableFuture().join());
            assertThrows(Exception.class, () -> limited.applyBlockEdit(new DocumentBlockEdit(state.documentId(), state.revision(), 0, 0, "@Name")).toCompletableFuture().join());
        } finally { FxTestUtil.runAndWait(limited::close); }
        var state = read();
        var stale = new DocumentImageEdit(state.documentId(), state.revision(), 0, 0, RED);
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("Changed")));
        assertThrows(Exception.class, () -> session.applyImageEdit(stale).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.applyBlockEdit(new DocumentBlockEdit("foreign", read().revision(), 0, 0, "@Name")).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        state = read(); final var readonly = state;
        assertThrows(Exception.class, () -> session.applyLinks(new DocumentLinks(readonly.documentId(), readonly.revision(), List.of(new DocumentLinks.Span(0, 1, "")))).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.applyImageEdit(new DocumentImageEdit(readonly.documentId(), readonly.revision(), 0, 0, RED)).toCompletableFuture().join());
        assertThrows(Exception.class, () -> session.applyBlockEdit(new DocumentBlockEdit(readonly.documentId(), readonly.revision(), 0, 0, "@Name")).toCompletableFuture().join());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(true));
        var pending = new AtomicReference<CompletionStage<Long>>(); var current = read();
        FxTestUtil.runAndWait(() -> {
            var thread = new Thread(() -> pending.set(session.applyImageEdit(new DocumentImageEdit(current.documentId(), current.revision(), 0, 0, RED))));
            thread.start();
            try { thread.join(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new AssertionError(interrupted); }
            session.revoke();
        });
        assertThrows(Exception.class, () -> pending.get().toCompletableFuture().join());
        assertEquals("Changed", document().getText());
    }
    @Test void textAndImageLinkClicksUseTheHostConfirmationAndCancellationPath() {
        var confirmed = new AtomicBoolean();
        FxTestUtil.runAndWait(() -> {
            var factory = editor.getControl().getLinkCallbackFactory();
            assertNotNull(factory.apply(new javafx.scene.text.Text()));
            var callback = factory.apply(new ImageView()); assertNotNull(callback);
            Platform.runLater(() -> {
                for (Window window : List.copyOf(Window.getWindows())) {
                    if (window.getScene() == null) continue;
                    var root = window.getScene().getRoot();
                    var node = root instanceof DialogPane ? root : root.lookup(".dialog-pane");
                    if (node instanceof DialogPane pane) {
                        confirmed.set(true);
                        var cancel = pane.getButtonTypes().stream().filter(b -> b.getButtonData().isCancelButton()).findFirst().orElseThrow();
                        ((Button) pane.lookupButton(cancel)).fire();
                    }
                }
            });
            callback.accept("https://example.org");
        });
        assertTrue(confirmed.get());
    }
    @Test void genericTextEditsCannotBypassObjectConsentOrCreateNativeBlocks() {
        var limited = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, Set.of("document.read", "document.edit")));
        try {
            var state = limited.readDocument(limited.documentId()).toCompletableFuture().join();
            var encoded = new DocumentEdit(state.documentId(), state.revision(), List.of(new TextEdit(0, 0, "\ufeff@Name\ufeff")));
            assertThrows(Exception.class, () -> limited.applyEdit(encoded).toCompletableFuture().join());
            block(0, 0, "@Name");
            state = limited.readDocument(limited.documentId()).toCompletableFuture().join();
            var removeBlock = new DocumentEdit(state.documentId(), state.revision(), List.of(new TextEdit(0, 7, "")));
            assertThrows(Exception.class, () -> limited.applyEdit(removeBlock).toCompletableFuture().join());
            block(0, 7, null); image(0, 0, RED);
            state = limited.readDocument(limited.documentId()).toCompletableFuture().join();
            int end = document().getDecorations().getFirst().getLength();
            var removeImage = new DocumentEdit(state.documentId(), state.revision(), List.of(new TextEdit(0, end, "")));
            assertThrows(Exception.class, () -> limited.applyEdit(removeImage).toCompletableFuture().join());
            assertTrue(document().getDecorations().getFirst().getDecoration() instanceof ImageDecoration);
        } finally { FxTestUtil.runAndWait(limited::close); }
    }
}
