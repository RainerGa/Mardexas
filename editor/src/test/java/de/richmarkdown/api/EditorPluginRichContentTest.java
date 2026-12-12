/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.Document;
import com.gluonhq.richtextarea.model.ImageDecoration;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginRichContentTest {
    private static final Set<String> GRANTS = Set.of("content.rich", "file.import", "document.edit", "document.format", "document.paragraphs", "document.images", "document.tables");
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    private static <T> T await(CompletionStage<T> pending) throws Exception { return pending.toCompletableFuture().get(8, TimeUnit.SECONDS); }
    private static PluginDocument content() {
        return new PluginDocument(List.of(new PluginDocument.Block(new PluginRenderers.Block(0, List.of()), null, null),
                new PluginDocument.Block(null, new DocumentImageEdit.Pixels(1, 1, "/wAA/w=="), null),
                new PluginDocument.Block(null, null, new DocumentTable(List.of(List.of(new DocumentTable.Cell("cell 😀", DocumentTable.Alignment.CENTER)))))));
    }
    @Test void fixedRendererPreservesEmptyParagraphsPixelsAndTableStructure() throws Exception {
        Document rendered = PluginRenderedDocuments.create(new PluginDocument.Result(true, content()), new Document("source"));
        assertTrue(rendered.getText().startsWith("\ndata:image/png;base64,"));
        var image = rendered.getDecorations().stream().map(run -> run.getDecoration()).filter(ImageDecoration.class::isInstance)
                .map(ImageDecoration.class::cast).findFirst().orElseThrow();
        byte[] png = java.util.Base64.getDecoder().decode(image.getUrl().substring("data:image/png;base64,".length()));
        var decoded = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(png));
        assertEquals(1, decoded.getWidth()); assertEquals(1, decoded.getHeight()); assertEquals(0xffff0000, decoded.getRGB(0, 0));
        int table = rendered.getText().indexOf("cell 😀");
        assertEquals("cell 😀", PluginTableEdits.read(rendered, new DocumentPosition("doc", 0, table), true).table().rows().getFirst().getFirst().text());
    }
    @Test void richImportRequiresEveryMutationGrantAndRejectsLateOrCancelledResults() throws Exception {
        try (var host = new Host(GRANTS)) {
            var captured = FxTestUtil.callAndWait(host.session::captureFileImport);
            for (String missing : List.of("content.rich", "document.format", "document.images", "document.tables")) {
                var signed = new java.util.HashSet<>(GRANTS); signed.remove(missing);
                assertThrows(ExecutionException.class, () -> await(host.session.appendRichImport(captured, content(), signed, () -> false)), missing);
                assertEquals("before", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            }
            assertThrows(ExecutionException.class, () -> await(host.session.appendRichImport(captured, content(), GRANTS, () -> true)));
            FxTestUtil.runAndWait(() -> host.editor.replaceDocument(new Document("newer")));
            assertThrows(ExecutionException.class, () -> await(host.session.appendRichImport(captured, content(), GRANTS, () -> false)));
            assertEquals("newer", FxTestUtil.callAndWait(() -> host.editor.getDocumentSnapshot().getText()));
            var fresh = FxTestUtil.callAndWait(host.session::captureFileImport);
            FxTestUtil.runAndWait(() -> host.editor.getControl().setEditable(false));
            assertThrows(ExecutionException.class, () -> await(host.session.appendRichImport(fresh, content(), GRANTS, () -> false)));
        }
        var consent = new java.util.HashSet<>(GRANTS); consent.remove("document.images");
        try (var host = new Host(consent)) {
            var captured = FxTestUtil.callAndWait(host.session::captureFileImport);
            assertThrows(ExecutionException.class, () -> await(host.session.appendRichImport(captured, content(), GRANTS, () -> false)));
        }
    }
    @Test void aSaturatedPreparationQueueReturnsFailureInsteadOfLeavingRenderingPending() throws Exception {
        try (var host = new Host(GRANTS)) {
            var field = EditorPluginSession.class.getDeclaredField("PREPARATION"); field.setAccessible(true);
            var pool = (java.util.concurrent.ThreadPoolExecutor) field.get(null);
            var started = new java.util.concurrent.CountDownLatch(4);
            var release = new java.util.concurrent.CountDownLatch(1);
            var drained = new java.util.concurrent.CountDownLatch(20);
            Runnable blocked = () -> {
                started.countDown();
                try { release.await(); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
                finally { drained.countDown(); }
            };
            try {
                for (int i = 0; i < 4; i++) pool.execute(blocked);
                assertTrue(started.await(3, TimeUnit.SECONDS));
                for (int i = 0; i < 16; i++) pool.execute(blocked);
                var pending = host.session.renderOutput(new PluginDocument.Result(true, content()), new Document("source"));
                var failure = assertThrows(ExecutionException.class, () -> await(pending));
                assertInstanceOf(java.util.concurrent.RejectedExecutionException.class, failure.getCause());
            } finally { release.countDown(); assertTrue(drained.await(3, TimeUnit.SECONDS)); }
        }
    }

    @Test void modelCaptureRequiresIndependentConsentAndSupportsReadOnlyDocuments() throws Exception {
        try (var host = new Host(Set.of("file.export", "document.read"))) {
            FxTestUtil.runAndWait(() -> assertThrows(SecurityException.class, () -> host.session.captureModelExport("literal")));
        }
        try (var host = new Host(Set.of("file.export", "document.read", "content.model"))) {
            FxTestUtil.runAndWait(() -> host.editor.getControl().setEditable(false));
            FxTestUtil.runAndWait(() -> assertThrows(SecurityException.class, () -> host.session.captureFieldModelExport("literal")));
            var captured = FxTestUtil.callAndWait(() -> host.session.captureModelExport("literal"));
            assertEquals("before", captured.model().rawText());
            FxTestUtil.runAndWait(host.session::close);
            FxTestUtil.runAndWait(() -> assertThrows(IllegalStateException.class, () -> host.session.captureModelExport("literal")));
        }
    }

    @Test void fieldModelCaptureRequiresBothGrantsAndRejectsDisposedScopes() throws Exception {
        try (var host = new Host(Set.of("file.export", "document.read", "content.fields"))) {
            FxTestUtil.runAndWait(() -> assertThrows(SecurityException.class, () -> host.session.captureFieldModelExport("literal")));
        }
        try (var host = new Host(Set.of("file.export", "document.read", "content.model", "content.fields"))) {
            FxTestUtil.runAndWait(() -> host.editor.getControl().setEditable(false));
            var captured = FxTestUtil.callAndWait(() -> host.session.captureFieldModelExport("literal"));
            assertEquals("before", captured.source().model().rawText()); assertTrue(captured.fields().isEmpty());
            FxTestUtil.runAndWait(host.session::close);
            FxTestUtil.runAndWait(() -> assertThrows(IllegalStateException.class, () -> host.session.captureFieldModelExport("literal")));
        }
    }

    @Test void richImportCommitsAllObjectsAsOneUndoTransaction() throws Exception {
        try (var host = new Host(GRANTS)) {
            var captured = FxTestUtil.callAndWait(host.session::captureFileImport);
            await(host.session.appendRichImport(captured, content(), GRANTS, () -> false));
            FxTestUtil.runAndWait(() -> {
                assertTrue(host.editor.getDocumentSnapshot().getText().startsWith("before\n\ndata:image/png;base64,"));
                var model = ((RichTextAreaSkin) host.editor.getControl().getSkin()).getViewModel();
                assertTrue(model.undoImmediately()); assertEquals("before", host.editor.getDocumentSnapshot().getText());
                assertTrue(model.redoImmediately()); assertTrue(host.editor.getDocumentSnapshot().getText().contains("cell 😀"));
            });
        }
    }
    private static final class Host implements AutoCloseable {
        final MarkdownEditor editor;
        final Stage stage;
        final EditorPluginSession session;
        Host(Set<String> permissions) throws Exception {
            editor = FxTestUtil.callAndWait(MarkdownEditor::new);
            stage = FxTestUtil.callAndWait(() -> { var window = new Stage(); window.setScene(new Scene(editor.getControl(), 640, 400)); window.show(); return window; });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("before")));
            session = FxTestUtil.callAndWait(() -> new EditorPluginSession(editor, permissions));
        }
        @Override public void close() {
            FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); editor.getControl().setSkin(null); });
        }
    }
}
