/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import com.gluonhq.richtextarea.model.*;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.markdown.*;
import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.concurrent.*;
import javafx.scene.Scene;
import javafx.stage.Stage;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginLiveModelTest {
    private MarkdownEditor editor; private EditorPluginSession session; private Stage stage;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor(); stage = new Stage(); stage.setScene(new Scene(editor.getControl(), 800, 500)); stage.show();
            editor.replaceDocument(new Document("Hello world"));
            session = new EditorPluginSession(editor, Set.of("document.read", "document.edit", "document.model.import", "document.fields", "document.layout", "document.metadata", "document.annotations", "ui.dialogs", "document.events.v2"));
            session.setPluginId("example.plugin");
        }); GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { session.close(); stage.hide(); }); }

    @Test void pluginDialogUsesSavedInterfaceSizeForContentAndButtons(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path profile) throws Exception {
        I18n.setSettingsStore(new ApplicationSettings(profile));
        try {
            I18n.setPreference("access.size", "21");
            var input = UiNode.leaf("name", UiNode.Kind.TEXT_FIELD, "Name", "");
            var pending = session.showDialog(new DialogSpec(session.documentId(), "form", "Form", input,
                    "OK", "Cancel", 5000));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var pane = pluginDialog();
                var field = (javafx.scene.control.TextField) pane.getContent();
                var cancel = (javafx.scene.control.Button) pane.lookupButton(pane.getButtonTypes().getLast());
                assertEquals(21, field.getFont().getSize(), 0.01);
                assertEquals(21, cancel.getFont().getSize(), 0.01);
                cancel.fire();
            });
            assertFalse(done(pending).confirmed());
        } finally {
            I18n.resetSettingsStore();
        }
    }
    private static <T> T done(CompletionStage<T> stage) throws Exception { return stage.toCompletableFuture().get(8, TimeUnit.SECONDS); }
    private DocumentModelV2.Query query() throws Exception { var snapshot = done(session.readDocument(session.documentId())); return new DocumentModelV2.Query(snapshot.documentId(), snapshot.revision()); }
    @Test void metadataAndLayoutAreSingleUndoTransactionsAndRejectStaleReadOnlyWrites() throws Exception {
        var before = query(); int undo = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        done(session.editMetadata(new DocumentModelV2.MetadataEdit(before, Map.of("TITLE", "A title", "custom", "日本語"))));
        assertEquals("A title", done(session.readMetadata(query())).get("TITLE"));
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); assertEquals(undo + 1, model.getUndoStackSize());
            assertTrue(model.undoImmediately()); assertTrue(editor.getDocumentSnapshot().getAttributes().properties().isEmpty());
            assertTrue(model.redoImmediately()); assertEquals("A title", editor.getDocumentSnapshot().getAttributes().properties().get("TITLE"));
        });
        assertThrows(ExecutionException.class, () -> done(session.editMetadata(new DocumentModelV2.MetadataEdit(before, Map.of()))));
        var fresh = query(); FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        assertThrows(ExecutionException.class, () -> done(session.editMetadata(new DocumentModelV2.MetadataEdit(fresh, Map.of()))));
    }
    @Test void layoutAndAnnotationEditsPreserveMetadataAndRejectStaleOrOutOfRangeAnchors() throws Exception {
        var metadata = Map.of("TITLE", "Review draft");
        done(session.editMetadata(new DocumentModelV2.MetadataEdit(query(), metadata)));
        var original = query();
        var layout = new DocumentModelV2.Layout(new PluginModelExport.Page("LETTER", "LANDSCAPE",
                10, 20, 30, 40), List.of(new PluginModelExport.HeaderFooter("HEADER", "FIRST_PAGE", "Header", 20, 10)));
        done(session.editLayout(new DocumentModelV2.LayoutEdit(original, layout)));
        var afterLayout = query();
        assertEquals(layout, done(session.readLayout(afterLayout)));
        assertThrows(ExecutionException.class, () -> done(session.readLayout(original)));
        var annotation = new DocumentModelV2.Annotation("review", 0, 5, "COMMENT", "Check", Map.of("state", "open"));
        done(session.editAnnotations(new DocumentModelV2.AnnotationsEdit(afterLayout, List.of(annotation))));
        var current = query();
        assertEquals(List.of(annotation), done(session.readAnnotations(current)));
        assertEquals(layout, done(session.readLayout(current)));
        assertEquals(metadata, done(session.readMetadata(current)));
        var outside = new DocumentModelV2.Annotation("outside", 6, 12, "COMMENT", "Check", Map.of());
        assertThrows(ExecutionException.class, () -> done(session.editAnnotations(
                new DocumentModelV2.AnnotationsEdit(current, List.of(outside)))));
        assertThrows(ExecutionException.class, () -> done(session.editAnnotations(
                new DocumentModelV2.AnnotationsEdit(afterLayout, List.of()))));
        assertEquals(current, query());
        assertEquals(List.of(annotation), done(session.readAnnotations(current)));
        assertEquals("Hello world", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            assertTrue(model.undoImmediately());
            assertTrue(editor.getDocumentSnapshot().getAttributes().annotations().isEmpty());
        });
        assertEquals(layout, done(session.readLayout(query())));
        assertEquals(metadata, done(session.readMetadata(query())));
    }

    @Test void completeModelKeepsRichStylesFieldsLayoutAnnotationsAndPersistence() throws Exception {
        var q = query(); var original = done(session.readDocumentModel(q)).model();
        var layout = new DocumentModelV2.Layout(new PluginModelExport.Page("LETTER", "LANDSCAPE", 10, 20, 30, 40), List.of(new PluginModelExport.HeaderFooter("HEADER", "FIRST_PAGE", "Header", 20, 10)));
        var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "Hello world", "example.plugin", "reference", "{\"key\":3}");
        var annotation = new DocumentModelV2.Annotation("review-1", 0, 5, "COMMENT", "Review", Map.of("state", "open"));
        var model = new DocumentModelV2.Model(original.rawText(), original.runs(), 0, layout, List.of(field), Map.of("AUTHOR", "Author"), List.of(annotation), List.of());
        done(session.importDocumentModel(new DocumentModelV2.Transaction(q.documentId(), q.revision(), DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model)));
        var exported = done(session.readDocumentModel(query())).model(); assertEquals(model, exported);
        FxTestUtil.runAndWait(() -> {
            var document = editor.getDocumentSnapshot(); String markdown = new MarkdownWriter().write(document); assertTrue(markdown.startsWith("<!-- mardexas-model-v2 "));
            var loaded = new MarkdownParser().parseInto(markdown); assertEquals(exported, PluginModelSnapshots.captureV2(loaded, loaded.getCaretPosition()));
            var changed = new MarkdownParser().parseInto(markdown + "\nExternal edit"); assertTrue(changed.getAttributes().properties().isEmpty());
        });
    }
    @Test void fieldOwnershipAndObjectBoundariesAreEnforced() throws Exception {
        var q = query(); var field = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "Ref", "foreign.plugin", "ref", "{}");
        assertThrows(ExecutionException.class, () -> done(session.editField(new DocumentModelV2.FieldEdit(q, DocumentModelV2.FieldOperation.INSERT, 0, 0, field))));
        var owned = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "Ref", "example.plugin", "ref", "{}");
        done(session.editField(new DocumentModelV2.FieldEdit(q, DocumentModelV2.FieldOperation.INSERT, 0, 0, owned)));
        assertEquals("example.plugin", done(session.readFields(query())).getFirst().pluginId());
        var current = query();
        assertThrows(ExecutionException.class, () -> done(session.editField(new DocumentModelV2.FieldEdit(current, DocumentModelV2.FieldOperation.REMOVE, 1, 2, null))));
    }
    @Test void dialogValidatesRequiredValuesAndRevocationClosesIt() throws Exception {
        var root = new UiNode("name", UiNode.Kind.TEXT_FIELD, "Name", "", true, true, true, 0, 100, List.of(), List.of(), List.of(), List.of());
        var pending = session.showDialog(new DialogSpec(session.documentId(), "form", "Plugin form", root, "OK", "Cancel", 5000));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var dialogWindow = javafx.stage.Window.getWindows().stream().filter(w -> w != stage && w.getScene().getRoot() instanceof javafx.scene.control.DialogPane).findFirst().orElseThrow();
            var pane = (javafx.scene.control.DialogPane)dialogWindow.getScene().getRoot();
            var confirm = pane.getButtonTypes().stream().filter(t -> t.getButtonData() == javafx.scene.control.ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
            var button = (javafx.scene.control.Button)pane.lookupButton(confirm); assertTrue(button.isDisabled());
            ((javafx.scene.control.TextField)pane.getContent()).setText("Accepted"); assertFalse(button.isDisabled()); button.fire();
        });
        assertEquals(new DialogResult(true, Map.of("name", "Accepted")), done(pending));
        var revoked = session.showDialog(new DialogSpec(session.documentId(), "second", "Plugin form", root, "OK", "Cancel", 5000));
        GuiTestSupport.pulses(); FxTestUtil.runAndWait(session::close); assertFalse(done(revoked).confirmed());
    }
    @Test void dialogFocusesSelectedTextAndUsesCancelForDestructiveConfirmation() throws Exception {
        var input = UiNode.leaf("name", UiNode.Kind.TEXT_FIELD, "Name", "Existing name");
        var pending = session.showDialog(new DialogSpec(session.documentId(), "edit", "Edit", input, "Save", "Cancel", 5000));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var pane = pluginDialog();
            var field = (javafx.scene.control.TextField) pane.getContent();
            assertSame(field, pane.getScene().getFocusOwner());
            assertEquals("Existing name", field.getSelectedText());
            field.replaceSelection("New name");
            ((javafx.scene.control.Button) pane.lookupButton(pane.getButtonTypes().getFirst())).fire();
        });
        assertEquals(Map.of("name", "New name"), done(pending).values());
        var question = UiNode.leaf("question", UiNode.Kind.LABEL, "Delete?", "");
        var confirmation = session.showDialog(new DialogSpec(session.documentId(), "delete", "Delete", question, "Delete", "Cancel", 5000));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var pane = pluginDialog();
            var accept = (javafx.scene.control.Button) pane.lookupButton(pane.getButtonTypes().getFirst());
            var cancel = (javafx.scene.control.Button) pane.lookupButton(pane.getButtonTypes().getLast());
            assertFalse(accept.isDefaultButton());
            assertTrue(cancel.isDefaultButton());
            assertSame(cancel, pane.getScene().getFocusOwner());
            cancel.fire();
        });
        assertFalse(done(confirmation).confirmed());
    }

    private javafx.scene.control.DialogPane pluginDialog() {
        return javafx.stage.Window.getWindows().stream().filter(w -> w != stage && w.isShowing())
                .map(w -> w.getScene().getRoot()).filter(javafx.scene.control.DialogPane.class::isInstance)
                .map(javafx.scene.control.DialogPane.class::cast).findFirst().orElseThrow();
    }

    @Test void deltaEventsPreserveUtf16ChangesAcrossReplacementAndTerminalDelivery() throws Exception {
        var events = new ArrayList<DocumentEventV2>();
        var observer = FxTestUtil.callAndWait(() -> new EditorPluginEventsV2(editor, session, events::add));
        try {
            var q = query(); done(session.applyEdit(new DocumentEdit(q.documentId(), q.revision(), List.of(new TextEdit(5, 5, "!")))));
            FxTestUtil.runAndWait(() -> observer.emit(DocumentEventV2.Kind.SAVED));
            assertEquals(DocumentEventV2.Kind.OPENED, events.getFirst().kind());
            var changes = events.stream().filter(e -> e.kind() == DocumentEventV2.Kind.CHANGED).toList(); assertFalse(changes.isEmpty());
            assertEquals(1, changes.stream().flatMap(e -> e.deltas().stream()).mapToInt(d -> d.insertedLength() - d.removedLength()).sum());
            assertEquals(DocumentEventV2.Kind.SAVED, events.getLast().kind());
            FxTestUtil.runAndWait(() -> observer.emit(DocumentEventV2.Kind.CLOSED)); assertEquals(DocumentEventV2.Kind.CLOSED, events.getLast().kind());
        } finally { FxTestUtil.runAndWait(observer::close); }
    }
    @Test void richConverterPreservesListsTableCellLinksWidthsAndMedia() throws Exception {
        var imageBytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", imageBytes);
        String image = "data:image/png;base64," + Base64.getEncoder().encodeToString(imageBytes.toByteArray());
        var document = FxTestUtil.callAndWait(() -> new MarkdownParser().parseInto("- **First**\n- Second\n\n| A | B |\n| --- | --- |\n| [Link](https://example.org) | *Cell* |\n\n![Image](" + image + ")\n"));
        var runs = new ArrayList<DecorationModel>();
        for (var run : document.getDecorations()) {
            var paragraph = run.getParagraphDecoration();
            if (paragraph != null && paragraph.hasTableDecoration()) {
                var table = paragraph.getTableDecoration();
                double[] widths = new double[table.getColumns()]; Arrays.fill(widths, 80); widths[0] = 160;
                paragraph = ParagraphDecoration.builder().fromDecoration(paragraph).tableDecoration(new TableDecoration(table.getRows(), table.getColumns(), table.getCellAlignment(), widths)).build();
            }
            runs.add(new DecorationModel(run.getStart(), run.getLength(), run.getDecoration(), paragraph));
        }
        var rich = new Document(document.getText(), runs, 0, document.getPageFormat(), document.getHeadersFooters(), new DocumentAttributes(Map.of("TITLE", "Converter"), List.of()));
        var model = PluginModelSnapshots.captureV2(rich, 0); assertFalse(model.tableWidths().isEmpty());
        assertTrue(model.runs().stream().anyMatch(run -> run.image() != null));
        var q = query(); done(session.importDocumentModel(new DocumentModelV2.Transaction(q.documentId(), q.revision(), DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model)));
        var exported = done(session.readDocumentModel(query())).model(); assertEquals(model, exported);
        FxTestUtil.runAndWait(() -> {
            String markdown = new MarkdownWriter().write(editor.getDocumentSnapshot());
            assertEquals(exported, PluginModelSnapshots.captureV2(new MarkdownParser().parseInto(markdown), 0));
        });
    }
    @Test void refreshPreservesFieldStyleAndIsOneUndoStep() throws Exception {
        var q = query();
        var owned = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "Ref", "example.plugin", "ref", "{}");
        done(session.editField(new DocumentModelV2.FieldEdit(q, DocumentModelV2.FieldOperation.INSERT, 0, 0, owned)));
        int undo = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        done(session.refreshFields(field -> CompletableFuture.completedFuture("Updated")));
        assertEquals("UpdatedHello world", done(session.readDocument(session.documentId())).text());
        assertEquals("Updated", done(session.readFields(query())).getFirst().value());
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel();
            assertEquals(undo + 1, vm.getUndoStackSize()); assertTrue(vm.undoImmediately());
            assertEquals("RefHello world", editor.getDocumentSnapshot().getText());
        });
    }
    @Test void fieldRefreshIsAtomicForInvalidValuesAndConcurrentChanges() throws Exception {
        var original = query();
        assertEquals(original.revision(), done(session.refreshFields(field -> fail("No fields to refresh"))));
        var owned = new DocumentModelV2.Field(0, "PLUGIN_FIELD", "reference", "", "", "Ref",
                "example.plugin", "ref", "{}");
        done(session.editField(new DocumentModelV2.FieldEdit(original, DocumentModelV2.FieldOperation.INSERT, 0, 0, owned)));
        var current = query();
        for (String invalid : List.of("bad\0value", "x".repeat(16385))) {
            var failure = assertThrows(ExecutionException.class,
                    () -> done(session.refreshFields(field -> CompletableFuture.completedFuture(invalid))));
            assertInstanceOf(IllegalArgumentException.class, failure.getCause());
            assertEquals(current, query());
        }
        var reply = new CompletableFuture<String>();
        var requested = new CompletableFuture<DocumentModelV2.Field>();
        var pending = session.refreshFields(field -> {
            requested.complete(field);
            return reply;
        });
        assertEquals("Ref", done(requested).value());
        FxTestUtil.runAndWait(() -> editor.replaceDocument(new Document("Newer document")));
        reply.complete("Late reply");
        assertThrows(ExecutionException.class, () -> done(pending));
        assertEquals("Newer document", done(session.readDocument(session.documentId())).text());
        assertTrue(done(session.readFields(query())).isEmpty());
    }

    @Test void cursorAndRangeImportsUseActualCaretAndKeepSingleUndo() throws Exception {
        var original = done(session.readDocumentModel(query())).model();
        var run = original.runs().getFirst();
        var insertion = new DocumentModelV2.Model("X", List.of(new PluginModelExport.Run(0, 1, run.text(), null, run.paragraph())), 1,
                original.layout(), List.of(), Map.of(), List.of(), List.of());
        FxTestUtil.runAndWait(() -> ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().setCaretPosition(5));
        var q = query();
        done(session.importDocumentModel(new DocumentModelV2.Transaction(q.documentId(), q.revision(), DocumentModelV2.ImportMode.INSERT_AT_CARET, 0, 0, insertion)));
        assertEquals("HelloX world", done(session.readDocument(session.documentId())).text());
        q = query();
        done(session.importDocumentModel(new DocumentModelV2.Transaction(q.documentId(), q.revision(), DocumentModelV2.ImportMode.REPLACE_RANGE, 0, 5, insertion)));
        assertEquals("XX world", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> { assertTrue(((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().undoImmediately()); assertEquals("HelloX world", editor.getDocumentSnapshot().getText()); });
    }
    @Test void annotationSidebarNavigatesAndTracksNativeUndo() throws Exception {
        done(session.editAnnotations(new DocumentModelV2.AnnotationsEdit(query(), List.of(new DocumentModelV2.Annotation("review", 6, 11, "COMMENT", "Check", Map.of())))));
        FxTestUtil.runAndWait(() -> {
            try (var pane = new EditorAnnotationsPane(editor)) {
                assertTrue(pane.isVisible());
                var list = (javafx.scene.control.ListView<?>)pane.getChildren().get(1); list.getSelectionModel().select(0);
                assertEquals(6, editor.getControl().getSelection().getStart()); assertEquals(11, editor.getControl().getSelection().getEnd());
                var vm = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel();
                assertTrue(vm.undoImmediately()); assertFalse(pane.isVisible()); assertTrue(vm.redoImmediately()); assertTrue(pane.isVisible());
            }
        });
    }
    @Test void compressedImageBeyondLegacyPixelLimitImportsAsOneUndoStep() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(512, 512, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
        byte[] image = bytes.toByteArray(); String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(image));
        var q = query();
        int undo = FxTestUtil.callAndWait(() -> ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel().getUndoStackSize());
        done(session.uploadImage(new DocumentImageStreamEdit(q.documentId(), q.revision(), "large", 0, 0, "image/png", image.length, hash, 0, Base64.getEncoder().encodeToString(image), true)));
        var model = done(session.readDocumentModel(query())).model(); assertTrue(model.runs().getFirst().image().url().startsWith("data:image/png;base64,"));
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin)editor.getControl().getSkin()).getViewModel(); assertEquals(undo + 1, vm.getUndoStackSize());
            assertTrue(vm.undoImmediately()); assertEquals("Hello world", editor.getDocumentSnapshot().getText());
        });
    }
    @Test void modelImagesRejectInvalidDataAndOversizedHeadersBeforeNativeImport() throws Exception {
        var original = done(session.readDocumentModel(query())).model();
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB), "png", bytes);
        byte[] oversized = bytes.toByteArray(); java.nio.ByteBuffer.wrap(oversized).putInt(16, 20000);
        for (byte[] invalid : List.of(new byte[] {1, 2, 3}, oversized)) {
            String url = "data:image/png;base64," + Base64.getEncoder().encodeToString(invalid);
            var run = new PluginModelExport.Run(0, url.length(), null, new PluginModelExport.Image(url, -1, -1, null), original.runs().getFirst().paragraph());
            var model = new DocumentModelV2.Model(url, List.of(run), 0, original.layout(), List.of(), Map.of(), List.of(), List.of());
            var q = query();
            assertThrows(ExecutionException.class, () -> done(session.importDocumentModel(new DocumentModelV2.Transaction(q.documentId(), q.revision(), DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, model))));
            assertEquals("Hello world", done(session.readDocument(session.documentId())).text());
        }
    }
    @Test void imageUploadChecksRevisionAndWritePermissionForEachChunkBeforeCommitting() throws Exception {
        var bytes = new java.io.ByteArrayOutputStream();
        javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(2, 2, java.awt.image.BufferedImage.TYPE_INT_RGB),
                "png", bytes);
        byte[] image = bytes.toByteArray();
        String hash = HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(image));
        var current = query();
        String start = Base64.getEncoder().encodeToString(Arrays.copyOfRange(image, 0, 8));
        String end = Base64.getEncoder().encodeToString(Arrays.copyOfRange(image, 8, image.length));
        var first = new DocumentImageStreamEdit(current.documentId(), current.revision(), "image",
                0, 5, "image/png", image.length, hash, 0, start, false);
        var last = new DocumentImageStreamEdit(current.documentId(), current.revision(), "image",
                0, 5, "image/png", image.length, hash, 8, end, true);
        assertEquals(current.revision(), done(session.uploadImage(first)));
        assertEquals("Hello world", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        assertThrows(ExecutionException.class, () -> done(session.uploadImage(last)));
        assertEquals("Hello world", done(session.readDocument(session.documentId())).text());
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(true));
        assertThrows(ExecutionException.class, () -> done(session.uploadImage(last)));
        assertEquals(current.revision(), done(session.uploadImage(first)));
        assertTrue(done(session.uploadImage(last)) > current.revision());
        var model = done(session.readDocumentModel(query())).model();
        assertEquals("data:image/png;base64," + Base64.getEncoder().encodeToString(image),
                model.runs().getFirst().image().url());
        assertTrue(model.rawText().endsWith(" world"));
        assertThrows(ExecutionException.class, () -> done(session.uploadImage(first)));
        FxTestUtil.runAndWait(() -> {
            var vm = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            assertTrue(vm.undoImmediately());
            assertEquals("Hello world", editor.getDocumentSnapshot().getText());
        });
    }

    @Test void imageStreamRejectsWrongSequenceAndChecksumWithoutChangingDocument() {
        var uploads = new PluginImageUploads(); String sha = "0".repeat(64);
        var first = new DocumentImageStreamEdit("doc", 1, "upload", 0, 0, "image/png", 2, sha, 0, "AQ==", false);
        assertNull(uploads.accept(first));
        assertThrows(IllegalArgumentException.class, () -> uploads.accept(first));
        assertThrows(IllegalArgumentException.class, () -> uploads.accept(new DocumentImageStreamEdit("doc", 1, "upload", 0, 0, "image/png", 2, sha, 0, "AQI=", true)));
    }
}
