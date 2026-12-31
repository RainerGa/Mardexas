package de.richmarkdown.ui.dialogs;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.io.MarkdownLibraryStore;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class WritingAssistDialogsTest {
    @TempDir Path root;
    @BeforeAll static void startFx() throws Exception { FxTestUtil.startToolkit(); }

    private static Stage owner() {
        Stage stage = new Stage();
        stage.setScene(new javafx.scene.Scene(new javafx.scene.layout.StackPane()));
        return stage;
    }

    @Test void fieldsDialogProducesOrdinaryMarkdownAndCancelDoesNotInsert() {
        FxTestUtil.runAndWait(() -> {
            TemplateFieldsDialog dialog = new TemplateFieldsDialog(owner(), "# ${Titel}\n${Name}");
            ((TextField) ((javafx.scene.control.ScrollPane) dialog.getDialogPane().getContent()).getContent().lookup("#template-field-0")).setText("Hallo");
            ((TextField) ((javafx.scene.control.ScrollPane) dialog.getDialogPane().getContent()).getContent().lookup("#template-field-1")).setText("Welt");
            assertEquals("# Hallo\nWelt", dialog.getResultConverter().call(ButtonType.OK));
            assertNull(dialog.getResultConverter().call(ButtonType.CANCEL));
            assertEquals("plain", TemplateFieldsDialog.resolve(null, "plain").orElseThrow());
        });
    }

    @Test void libraryDialogPrefillsCurrentMarkdownAndCancelPreservesDisk() throws Exception {
        var store = new MarkdownLibraryStore(root, MarkdownLibraryStore.Kind.TEMPLATE);
        FxTestUtil.runAndWait(() -> {
            WritingLibraryDialog dialog = new WritingLibraryDialog(owner(), store,
                    MarkdownLibraryStore.Kind.TEMPLATE, "# Current\nText");
            assertEquals("# Current\nText", ((TextArea) dialog.getDialogPane().lookup("#library-content")).getText());
            assertNull(dialog.getResultConverter().call(ButtonType.CANCEL));
            var use = dialog.getDialogPane().getButtonTypes().getFirst();
            assertEquals("# Current\nText", dialog.getResultConverter().call(use));
            for (var type : dialog.getDialogPane().getButtonTypes()) {
                assertNotNull(((Button) dialog.getDialogPane().lookupButton(type)).getTooltip());
            }
            TextField shortcut = (TextField) dialog.getDialogPane().lookup("#library-shortcut");
            assertFalse(shortcut.isVisible());
        });
        assertTrue(store.list().isEmpty());
    }

    @Test void libraryDialogSavesUpdatesAndDeletesOnlyAfterConfirmation() throws Exception {
        var kind = MarkdownLibraryStore.Kind.SNIPPET;
        var store = new MarkdownLibraryStore(root, kind);
        var original = store.save(null, "Address", ";addr", "First");
        var dialog = FxTestUtil.callAndWait(() -> {
            var created = new WritingLibraryDialog(owner(), store, kind, "");
            created.show();
            return created;
        });
        try {
            awaitLibrary(dialog);
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                var list = (ListView<?>) pane.lookup("#library-list");
                assertEquals(java.util.List.of(original), list.getItems());
                list.getSelectionModel().selectFirst();
                assertEquals("Address", ((TextField) pane.lookup("#library-name")).getText());
                assertEquals(";addr", ((TextField) pane.lookup("#library-shortcut")).getText());
                var content = (TextArea) pane.lookup("#library-content");
                assertEquals("First", content.getText());
                content.setText("Updated");
                libraryButton(pane, "Speichern").fire();
                assertTrue(pane.getContent().isDisabled());
            });
            awaitLibrary(dialog);
            assertEquals(1, store.list().size());
            assertEquals(original.id(), store.list().getFirst().id());
            assertEquals("Updated", store.list().getFirst().content());
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                assertEquals("Address", ((TextField) pane.lookup("#library-name")).getText());
                answerDelete(pane, ButtonType.CANCEL);
                libraryButton(pane, "Neu").fire();
                assertTrue(libraryButton(pane, "Löschen").isDisabled());
                assertEquals("", ((TextField) pane.lookup("#library-shortcut")).getText());
                assertEquals("", ((TextArea) pane.lookup("#library-content")).getText());
                libraryButton(pane, "Speichern").fire();
            });
            awaitLibrary(dialog);
            assertEquals(1, store.list().size());
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                var body = (javafx.scene.layout.VBox) pane.getContent();
                var status = (Label) body.getChildren().getLast();
                assertTrue(status.getText().startsWith("Fehler:"));
                ((ListView<?>) pane.lookup("#library-list")).getSelectionModel().selectFirst();
                answerDelete(pane, ButtonType.OK);
            });
            awaitLibrary(dialog);
            assertTrue(store.list().isEmpty());
            FxTestUtil.runAndWait(() -> {
                var pane = dialog.getDialogPane();
                assertTrue(((ListView<?>) pane.lookup("#library-list")).getItems().isEmpty());
                assertEquals("", ((TextArea) pane.lookup("#library-content")).getText());
            });
        } finally {
            FxTestUtil.runAndWait(dialog::close);
        }
    }

    private static void awaitLibrary(WritingLibraryDialog dialog) throws Exception {
        org.testfx.util.WaitForAsyncUtils.waitFor(5, TimeUnit.SECONDS,
                () -> FxTestUtil.callAndWait(() -> !dialog.getDialogPane().getContent().isDisabled()));
    }

    private static Button libraryButton(DialogPane pane, String name) {
        return pane.getContent().lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(button -> name.equals(button.getText())).findFirst().orElseThrow();
    }

    private static void answerDelete(DialogPane pane, ButtonType answer) {
        javafx.application.Platform.runLater(() -> {
            var confirmation = javafx.stage.Window.getWindows().stream()
                    .map(window -> window.getScene().getRoot()).filter(DialogPane.class::isInstance)
                    .map(DialogPane.class::cast).filter(other -> other.getButtonTypes().contains(ButtonType.OK))
                    .findFirst().orElseThrow();
            ((Button) confirmation.lookupButton(answer)).fire();
        });
        libraryButton(pane, "Löschen").fire();
    }

    @Test void snippetShortcutFieldAndMenuActionsAreAvailable() {
        FxTestUtil.runAndWait(() -> {
            WritingLibraryDialog dialog = new WritingLibraryDialog(owner(),
                    new MarkdownLibraryStore(root, MarkdownLibraryStore.Kind.SNIPPET),
                    MarkdownLibraryStore.Kind.SNIPPET, "");
            assertTrue(dialog.getDialogPane().lookup("#library-shortcut").isVisible());
            assertTrue(dialog.getDialogPane().lookupButton(dialog.getDialogPane().getButtonTypes().getFirst()).isDisable());
            AtomicReference<String> insertion = new AtomicReference<>();
            Menu menu = WritingAssistActions.createMenu(null, () -> "current", () -> "selection", insertion::set, insertion::set);
            assertEquals(9, menu.getItems().size());
            assertEquals(7, menu.getItems().stream().filter(item -> item.getOnAction() != null).count());
            assertNull(insertion.get());
        });
    }
    @Test void specialCharacterDialogInsertsMarkdownPunctuationLiterallyAtCaret() {
        var editor = FxTestUtil.callAndWait(de.richmarkdown.editor.MarkdownEditor::new);
        Stage stage = FxTestUtil.callAndWait(() -> {
            Stage created = new Stage();
            created.setScene(new javafx.scene.Scene(new javafx.scene.layout.StackPane(editor.getControl()), 650, 450));
            created.show(); editor.setMarkdown("context"); return created;
        });
        for (int i = 0; i < 4; i++) FxTestUtil.flushFxEvents();
        try {
            FxTestUtil.runAndWait(() -> {
                editor.goToPosition(7);
                var commands = new de.richmarkdown.features.editing.EditingCommands(editor);
                var menu = WritingAssistActions.createMenu(stage, editor::getMarkdownSource, () -> "",
                        value -> commands.paste(value, true), value -> commands.paste(value, false), ignored -> { });
                javafx.application.Platform.runLater(() -> {
                    var window = javafx.stage.Window.getWindows().stream().filter(candidate -> candidate != stage
                            && candidate.getScene().getRoot() instanceof javafx.scene.control.DialogPane).findFirst().orElseThrow();
                    var pane = (javafx.scene.control.DialogPane) window.getScene().getRoot();
                    ((TextField) pane.lookup(".text-field")).setText("U+002A");
                    ((Button) pane.lookupButton(ButtonType.OK)).fire();
                });
                menu.getItems().getLast().fire();
            });
            for (int i = 0; i < 4; i++) FxTestUtil.flushFxEvents();
            assertEquals("context*", FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
            assertEquals(8, FxTestUtil.callAndWait(editor.getControl()::getCaretPosition));
            FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
            for (int i = 0; i < 3; i++) FxTestUtil.flushFxEvents();
            assertEquals("context", FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
        } finally { FxTestUtil.runAndWait(stage::close); }
    }

}
