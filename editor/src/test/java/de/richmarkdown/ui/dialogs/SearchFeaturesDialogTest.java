package de.richmarkdown.ui.dialogs;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.findreplace.FindReplaceEngine;
import javafx.scene.control.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
class SearchFeaturesDialogTest {
    @TempDir Path directory;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @Test void previewResultSelectionAndTooltips() {
        FxTestUtil.runAndWait(() -> {
            var p = new FindReplaceEngine.ReplacementPreview("old", "new", new FindReplaceEngine.Match(0, 3));
            var dialog = new SearchResultsDialog(null, List.of(p), true, ignored -> { });
            dialog.show();
            assertEquals(1, dialog.getResultConverter().call(ButtonType.OK).size());
            var none = dialog.getDialogPane().lookupAll(".button").stream()
                    .filter(node -> node instanceof Button b && (b.getText().equals("Keine auswählen") || b.getText().equals("Select none")))
                    .map(node -> (Button) node).findFirst().orElseThrow();
            none.fire(); assertTrue(dialog.getResultConverter().call(ButtonType.OK).isEmpty());
            for (var node : dialog.getDialogPane().lookupAll(".button")) assertNotNull(((Button) node).getTooltip());
            dialog.close();
        });
    }
    @Test void folderAsyncResultsPreviewInvalidationAndCancellation() throws Exception {
        Files.writeString(directory.resolve("a.md"), "needle text");
        var dialog = FxTestUtil.callAndWait(() -> {
            var d = new FolderSearchDialog(null, ignored -> { }); d.show();
            d.directory.setText(directory.toString()); d.query.setText("needle"); d.replacement.setText("changed"); d.search(); return d;
        });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (FxTestUtil.callAndWait(() -> dialog.files.getItems().isEmpty()) && System.nanoTime() < deadline) Thread.sleep(20);
            assertEquals(1, FxTestUtil.callAndWait(() -> dialog.files.getItems().size()));
            while (FxTestUtil.callAndWait(() -> dialog.preview.getText().isEmpty()) && System.nanoTime() < deadline) Thread.sleep(20);
            assertTrue(FxTestUtil.callAndWait(() -> dialog.preview.getText()).contains("changed text"));
            FxTestUtil.runAndWait(() -> {
                dialog.query.setText("different");
                assertTrue(((Button) dialog.getScene().lookup("#folder-search-apply")).isDisabled());
                dialog.cancelWork();
                for (var node : dialog.getScene().getRoot().lookupAll(".button")) {
                    if (node instanceof Button b) assertNotNull(b.getTooltip());
                }
            });
        } finally { FxTestUtil.runAndWait(dialog::close); }
    }
    @Test void folderInvalidDirectoryReportsErrorWithoutBlockingUi() throws Exception {
        var dialog = FxTestUtil.callAndWait(() -> {
            var d = new FolderSearchDialog(null, ignored -> { }); d.show();
            d.directory.setText(directory.resolve("missing").toString()); d.query.setText("x"); d.search(); return d;
        });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (FxTestUtil.callAndWait(() -> ((Button) dialog.getScene().lookup("#folder-search-start")).isDisabled()) && System.nanoTime() < deadline) Thread.sleep(20);
            assertFalse(FxTestUtil.callAndWait(() -> dialog.status.getText()).isEmpty());
            assertTrue(FxTestUtil.callAndWait(() -> dialog.files.getItems().isEmpty()));
        } finally { FxTestUtil.runAndWait(dialog::close); }
    }
    @Test void changingQueryDiscardsAnAlreadyQueuedPreview() throws Exception {
        Files.writeString(directory.resolve("a.md"), "needle text");
        var dialog = FxTestUtil.callAndWait(() -> {
            var d = new FolderSearchDialog(null, ignored -> { }); d.show();
            d.directory.setText(directory.toString()); d.query.setText("needle"); d.search(); return d;
        });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (FxTestUtil.callAndWait(() -> dialog.preview.getText().isEmpty()) && System.nanoTime() < deadline) Thread.sleep(20);
            assertFalse(FxTestUtil.callAndWait(() -> dialog.preview.getText().isEmpty()));
            FxTestUtil.runAndWait(() -> {
                // Both changes occur before a worker result can run on the FX thread.
                dialog.replacement.setText("changed");
                dialog.query.setText("different");
            });
            for (int i = 0; i < 10; i++) { Thread.sleep(20); FxTestUtil.flushFxEvents(); }
            FxTestUtil.runAndWait(() -> {
                assertEquals("", dialog.preview.getText());
                assertTrue(((Button) dialog.getScene().lookup("#folder-search-apply")).isDisabled());
                assertFalse(dialog.status.getText().contains("NullPointer"));
            });
        } finally { FxTestUtil.runAndWait(dialog::close); }
    }


    @Test void confirmedReplacementUpdatesOnlySelectedFilesAndClearsResults() throws Exception {
        Path first = Files.writeString(directory.resolve("a.md"), "needle one");
        Path second = Files.writeString(directory.resolve("b.md"), "needle two");
        var opened = new java.util.concurrent.atomic.AtomicReference<Path>();
        var dialog = FxTestUtil.callAndWait(() -> {
            var d = new FolderSearchDialog(null, opened::set);
            d.show();
            d.directory.setText(directory.toString());
            d.query.setText("needle");
            d.replacement.setText("new");
            d.search();
            d.search();
            return d;
        });
        try {
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8);
            while (FxTestUtil.callAndWait(() -> dialog.preview.getText().isEmpty()) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            FxTestUtil.runAndWait(() -> {
                assertEquals(2, dialog.files.getItems().size());
                dialog.files.fireEvent(new javafx.scene.input.MouseEvent(javafx.scene.input.MouseEvent.MOUSE_CLICKED,
                        1, 1, 1, 1, javafx.scene.input.MouseButton.PRIMARY, 2,
                        false, false, false, false, false, false, false, false, false, true, null));
                assertEquals(first, opened.get());
                var apply = (Button) dialog.getScene().lookup("#folder-search-apply");
                var buttons = dialog.getScene().getRoot().lookupAll(".button").stream()
                        .filter(Button.class::isInstance).map(Button.class::cast).toList();
                buttons.stream().filter(b -> List.of("Keine auswählen", "Select none").contains(b.getText()))
                        .findFirst().orElseThrow().fire();
                apply.fire();
                assertTrue(dialog.status.getText().contains("ausgewählt") || dialog.status.getText().contains("selected"));
                buttons.stream().filter(b -> List.of("Alle auswählen", "Select all").contains(b.getText()))
                        .findFirst().orElseThrow().fire();
                dialog.files.applyCss();
                dialog.files.layout();
                var check = dialog.files.lookupAll(".check-box").stream().filter(CheckBox.class::isInstance)
                        .map(CheckBox.class::cast).filter(b -> b.getText().contains("b.md")).findFirst().orElseThrow();
                check.fire();
                javafx.application.Platform.runLater(() -> {
                    for (var window : List.copyOf(javafx.stage.Window.getWindows())) {
                        if (window.getScene().getRoot() instanceof DialogPane pane) {
                            ((Button) pane.lookupButton(ButtonType.OK)).fire();
                        }
                    }
                });
                apply.fire();
            });
            while (FxTestUtil.callAndWait(() -> !dialog.files.getItems().isEmpty()) && System.nanoTime() < deadline) {
                Thread.sleep(20);
            }
            assertEquals("new one", Files.readString(first));
            assertEquals("needle two", Files.readString(second));
            assertTrue(FxTestUtil.callAndWait(() -> dialog.preview.getText().isEmpty()));
            assertTrue(FxTestUtil.callAndWait(() -> dialog.status.getText()).contains(".bak"));
        } finally {
            FxTestUtil.runAndWait(dialog::close);
        }
    }
}
