package de.richmarkdown.features.tables;

import com.gluonhq.richtextarea.RichTextAreaSkin;
import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.ScrollBar;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.VBox;
import javafx.scene.layout.Priority;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;

import static org.junit.jupiter.api.Assertions.*;

/** Rendered Stage, real Glass mouse/keyboard input, actual menu handlers and undo history. */
class TableMenuGuiTest {
    private MarkdownEditor editor;
    private Stage stage;
    private Menu menu;
    private MenuBar bar;

    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @AfterEach void close() { FxTestUtil.hideAllWindows(); }

    private void open(String markdown) throws Exception {
        open(markdown, false);
    }

    private void open(String markdown, boolean viewportLayout) throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            if (viewportLayout) editor.getControl().enableViewportLayout();
            stage = new Stage();
            menu = TableTools.createMenu(editor, () -> stage);
            bar = new MenuBar(menu);
            VBox pane = new VBox(bar, editor.getControl());
            VBox.setVgrow(editor.getControl(), Priority.ALWAYS);
            stage.setScene(new Scene(pane, 780, 440));
            stage.show();
            editor.setMarkdown(markdown);
        });
        GuiTestSupport.pulses();
    }

    private void showMenu() throws Exception {
        Node node = FxTestUtil.callAndWait(() -> bar.lookup(".menu"));
        assertNotNull(node);
        GuiTestSupport.click(node, 20, node.getBoundsInLocal().getHeight() / 2);
        assertTrue(FxTestUtil.callAndWait(menu::isShowing));
    }

    private void clickItem(String text) throws Exception {
        Node label = FxTestUtil.callAndWait(() -> Window.getWindows().stream()
                .filter(Window::isShowing).filter(window -> window.getScene() != null)
                .flatMap(window -> window.getScene().getRoot().lookupAll(".label").stream())
                .filter(Label.class::isInstance).map(Label.class::cast)
                .filter(node -> text.equals(node.getText())).findFirst().orElseThrow());
        GuiTestSupport.click(label, 5, label.getBoundsInLocal().getHeight() / 2);
    }

    private String markdown() { return FxTestUtil.callAndWait(editor::getMarkdownSource); }
    private int caret() { return FxTestUtil.callAndWait(() -> editor.getControl().getCaretPosition()); }
    private double scroll() { return FxTestUtil.callAndWait(() -> ((ScrollBar) editor.getControl().lookup(".scroll-bar:vertical")).getValue()); }

    private void go(int exported) throws Exception {
        FxTestUtil.runAndWait(() -> {
            var model = ((RichTextAreaSkin) editor.getControl().getSkin()).getViewModel();
            editor.goToPosition(model.getTextBuffer().getInternalPosition(exported));
        });
        GuiTestSupport.pulses();
    }

    @Test void typingSpaceAtEndOfTableCellKeepsTableAtTheSameScreenPosition() throws Exception {
        open("Absatz vor der Tabelle.\n\n".repeat(45)
                + "| Name | Zahl |\n| --- | --- |\n| AlphaBeta | Zielwert |\n\n"
                + "Nach der Tabelle.\n\n".repeat(45));
        String original = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText());
        int start = original.indexOf("AlphaBeta\u200bZielwert");
        assertTrue(start >= 0);
        int position = start + "AlphaBeta".length();
        go(position);
        assertTrue(FxTestUtil.callAndWait(() -> editor.getControl().isFocused()));
        assertEquals(position, caret());
        assertTrue(scroll() > 0 && scroll() < 1, "The table must be inside a scrollable document");
        double before = tableAnchorScreenY();
        GuiTestSupport.key(KeyCode.SPACE);
        assertEquals(position + 1, caret());
        assertEquals(original.replace("AlphaBeta\u200bZielwert", "AlphaBeta \u200bZielwert"),
                FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
        assertEquals(before, tableAnchorScreenY(), 0.5, "Typing a space must not move the table vertically");
    }

    @Test void typingAtCellEndKeepsDocumentStationary() throws Exception {
        assertStableCellTyping("Hallo Welt".length());
    }

    @Test void typingBeforeWKeepsVisibleCaretOnTheSameLine() throws Exception {
        assertStableCellTyping("Hallo ".length());
    }

    private void assertStableCellTyping(int offset) throws Exception {
        open("Absatz vor der Tabelle.\n\n".repeat(45)
                + "| Name | Zahl |\n| --- | --- |\n| Hallo Welt | Zielwert |\n\n"
                + "Nach der Tabelle.\n\n".repeat(45), true);
        String text = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText());
        int start = text.indexOf("Hallo Welt");
        assertTrue(start >= 0);
        int position = start + offset;
        go(position);
        FxTestUtil.runAndWait(() -> {
            var flow = (javafx.scene.control.skin.VirtualFlow<?>) editor.getControl().lookup(".virtual-flow");
            var bounds = flow.localToScreen(flow.getBoundsInLocal());
            var shape = visibleCaret();
            double bottom = shape.localToScreen(shape.getBoundsInLocal()).getMaxY();
            flow.scrollPixels(bottom - bounds.getMaxY() + 32);
        });
        GuiTestSupport.pulses();
        Node shape = FxTestUtil.callAndWait(this::visibleCaret);
        var point = FxTestUtil.callAndWait(() -> shape.getBoundsInLocal());
        GuiTestSupport.click(shape, point.getCenterX(), point.getCenterY());
        assertEquals(position, caret());
        double tableY = tableAnchorScreenY();
        double caretY = visibleCaretScreenY();
        for (KeyCode key : new KeyCode[]{KeyCode.A, KeyCode.B, KeyCode.C, KeyCode.D}) {
            GuiTestSupport.key(key);
            text = text.substring(0, position) + key.getName().toLowerCase(java.util.Locale.ROOT)
                    + text.substring(position);
            assertEquals(++position, caret());
            assertEquals(text, FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText()));
            assertEquals(tableY, tableAnchorScreenY(), 0.5, "Table moved after " + key);
            assertEquals(caretY, visibleCaretScreenY(), 0.5, "Caret moved vertically after " + key);
        }
    }

    @Test void wrappedTableTextFitsItsRowWithCalculationButton() throws Exception {
        open("""
                | Bereich | Verbindliche Prüfungen |
                | --- | --- |
                | Vollständigkeit | Mengenvergleich der Befehls-IDs beider Oberflächen; alle Aktionen, Menügruppen, dynamischen Varianten und Überlaufmenüs haben zugeordnete Icons. |
                | Kontext | Listenpunkt, normaler Absatz, Überschrift, Code, Tabelle, Bild, leeres Dokument, schreibgeschütztes Dokument, fehlende Datei und ungeeignete Auswahl. Verfügbarkeit aktualisiert sich ohne vorheriges Öffnen eines klassischen Menüs. |
                | Ausführung | Derselbe Befehl führt in beiden Oberflächen zum gleichen Text-/Markdown-Ergebnis, zu gleicher Auswahl und identischem Undo/Redo. Toggles schalten einmal; Kürzel lösen einmal aus. Gemischt formatierte Auswahlen und der Abbruch geöffneter Dialoge werden berücksichtigt. |
                """, true);
        for (int width = 950; width <= 1080; width += 10) {
            int targetWidth = width;
            FxTestUtil.runAndWait(() -> stage.setWidth(targetWidth));
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var grid = (javafx.scene.layout.GridPane) editor.getControl().lookup(".table");
                assertNotNull(editor.getControl().lookup(".table-calculation-button"));
                for (int row = 1; row < 4; row++) {
                    var flow = (javafx.scene.text.TextFlow) grid.getChildren().get(row * 2 + 1).lookup(".text-flow");
                    double required = flow.prefHeight(flow.getWidth()) + flow.getLayoutY();
                    double available = grid.getCellBounds(1, row).getHeight();
                    assertTrue(required <= available + 0.5,
                            "Width " + targetWidth + ", row " + row + ": " + required + " > " + available
                                    + " (flow width " + flow.getWidth() + ", preferred " + flow.getPrefWidth() + ")");
                }
            });
        }
    }

    @Test void typingShowsOnlyTheInsertionCaretOnEveryPulse() throws Exception {
        open("| Name | Betrag | Ort |\n| --- | ---: | --- |\n| Hallo Welt | 42 | Berlin |\n", true);
        int start = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("42"));
        go(start + 1);
        var errors = new java.util.ArrayList<String>();
        var observedOffsets = new java.util.HashSet<Integer>();
        Runnable measure = () -> {
            var control = editor.getControl();
            var carets = control.lookupAll(".caret").stream()
                    .filter(n -> n.isVisible() && n.getOpacity() > 0 && !n.getBoundsInLocal().isEmpty()).toList();
            if (carets.size() > 1) errors.add("Visible carets: " + carets.size());
            for (Node shape : carets) {
                var flow = (javafx.scene.text.TextFlow) shape.getParent().lookup(".text-flow");
                int offset = control.getCaretPosition() - start;
                observedOffsets.add(offset);
                var expected = new javafx.scene.shape.Path(flow.getCaretShape(offset, true));
                double x = flow.localToScene(expected.getLayoutBounds()).getCenterX();
                double actual = shape.localToScene(shape.getLayoutBounds()).getCenterX();
                if (Math.abs(x - actual) > 1) errors.add(offset + ": " + actual + " vs " + x);
            }
        };
        FxTestUtil.runAndWait(() -> stage.getScene().addPostLayoutPulseListener(measure));
        try {
            for (KeyCode key : new KeyCode[]{KeyCode.DIGIT1, KeyCode.DIGIT2, KeyCode.DIGIT3, KeyCode.DIGIT4}) {
                GuiTestSupport.key(key);
            }
        } finally {
            FxTestUtil.runAndWait(() -> stage.getScene().removePostLayoutPulseListener(measure));
        }
        assertTrue(errors.isEmpty(), errors.toString());
        assertTrue(observedOffsets.containsAll(java.util.List.of(2, 3, 4, 5)), observedOffsets.toString());
    }

    @Test void typingKeepsWrappedRowsStableOnEveryPulse() throws Exception {
        open("Einleitung\n\n| Bereich | Beschreibung |\n| --- | --- |\n"
                + "| Kontext | " + "Ein langer Text in der Tabelle. ".repeat(5) + "|\n"
                + "| Ausführung | Ergebnis |\n\nNach der Tabelle", true);
        go(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("Kontext") + 3));
        checkStableTableDuringTyping();
    }

    @Test void typingKeepsThreeColumnBoundariesStableOnEveryPulse() throws Exception {
        open("| Name | Betrag | Ort |\n| --- | --- | --- |\n| Hallo Welt | 42 | Berlin |\n", true);
        String text = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText());
        go(text.indexOf("Hallo Welt") + 6);
        checkStableTableDuringTyping();
    }

    private void checkStableTableDuringTyping() throws Exception {
        var original = FxTestUtil.callAndWait(this::tableEdges);
        var samples = new java.util.ArrayList<java.util.List<Double>>();
        Runnable measure = () -> samples.add(tableEdges());
        var initialWidths = new java.util.ArrayList<Double>();
        Runnable beforeLayout = () -> {
            var grid = (javafx.scene.layout.GridPane) editor.getControl().lookup(".table");
            var box = (javafx.scene.layout.HBox) grid.getParent();
            initialWidths.add(box.getPrefWidth() - grid.getPrefWidth());
        };
        FxTestUtil.runAndWait(() -> stage.getScene().addPreLayoutPulseListener(beforeLayout));
        FxTestUtil.runAndWait(() -> stage.getScene().addPostLayoutPulseListener(measure));
        try {
            for (KeyCode key : new KeyCode[]{KeyCode.A, KeyCode.B, KeyCode.C, KeyCode.D}) {
                GuiTestSupport.key(key);
                assertEquals(original, FxTestUtil.callAndWait(this::tableEdges));
            }
        } finally {
            FxTestUtil.runAndWait(() -> stage.getScene().removePostLayoutPulseListener(measure));
            FxTestUtil.runAndWait(() -> stage.getScene().removePreLayoutPulseListener(beforeLayout));
        }
        assertFalse(samples.isEmpty());
        assertFalse(initialWidths.isEmpty());
        for (double width : initialWidths) assertEquals(26d, width, 0.01);
        for (var edges : samples) assertEquals(original, edges);
    }

    private java.util.List<Double> tableEdges() {
        var grid = (javafx.scene.layout.GridPane) editor.getControl().lookup(".table");
        var edges = new java.util.ArrayList<Double>();
        for (int column = 0; column < grid.getColumnCount(); column++) {
            edges.add(grid.localToScreen(grid.getCellBounds(column, 0)).getMinX());
        }
        for (int row = 0; row < grid.getRowCount(); row++) {
            var bounds = grid.localToScreen(grid.getCellBounds(0, row));
            edges.add(bounds.getMinY());
            edges.add(bounds.getMaxY());
        }
        return edges;
    }

    private Node visibleCaret() {
        var carets = editor.getControl().lookup(".table").lookupAll(".caret").stream()
                .filter(node -> node.isVisible() && node.getOpacity() > 0 && !node.getBoundsInLocal().isEmpty())
                .toList();
        assertEquals(1, carets.size());
        return carets.getFirst();
    }

    private double visibleCaretScreenY() {
        return FxTestUtil.callAndWait(() -> {
            Node caret = visibleCaret();
            return caret.localToScreen(caret.getBoundsInLocal()).getMinY();
        });
    }

    private double tableAnchorScreenY() {
        return FxTestUtil.callAndWait(() -> {
            Node table = editor.getControl().lookup(".table");
            assertNotNull(table, "The table must be rendered");
            double y = table.localToScreen(table.getBoundsInLocal()).getMinY();
            var viewport = editor.getControl().localToScreen(editor.getControl().getBoundsInLocal());
            assertTrue(y >= viewport.getMinY() && y < viewport.getMaxY(), "The table must be visible");
            return y;
        });
    }

    @Test void transposingThroughVisibleMenuKeepsCaretAndViewportAndIsUndoable() throws Exception {
        open("Absatz vor der Tabelle.\n\n".repeat(90)
                + "| Name | Zahl |\n| --- | --- |\n| **Beta** | 2 |\n| *Alpha* | 1 |\n\n"
                + "Nach der Tabelle.\n\n".repeat(30));
        String original = markdown();
        int position = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("Beta") + 2);
        go(position);
        double before = scroll();
        showMenu();
        clickItem("Transponieren");
        assertEquals(position, caret(), "The menu command must retain the active position in the table");
        assertEquals(before, scroll(), 0.04, "Editing a visible table must not jump to the document start");
        String changed = markdown();
        assertNotEquals(original, changed);
        assertTrue(changed.contains("**Beta**"));
        assertTrue(changed.contains("*Alpha*"));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        GuiTestSupport.pulses();
        assertEquals(original, markdown());
        assertEquals(position, caret());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().redo().execute(new javafx.event.ActionEvent()));
        GuiTestSupport.pulses();
        assertEquals(changed, markdown());
        assertEquals(position, caret());
    }

    @Test void clipboardMenuInsertsOrdinaryMarkdownAndUndoRestoresCaret() throws Exception {
        open("😀 Anfang");
        go(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().length()));
        int previous = caret();
        String original = markdown();
        FxTestUtil.runAndWait(() -> {
            ClipboardContent content = new ClipboardContent();
            content.putString("Name\tZahl\nAlpha\t2");
            Clipboard.getSystemClipboard().setContent(content);
        });
        showMenu();
        clickItem("Tabelle aus Zwischenablage (TSV)…");
        assertTrue(markdown().contains("| Name | Zahl |"));
        assertEquals(previous + 1, caret(), "Caret belongs in the newly inserted table, after its paragraph boundary");
        assertTrue(FxTestUtil.callAndWait(() -> editor.getControl().isFocused()));
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        GuiTestSupport.pulses();
        assertEquals(original, markdown());
        assertEquals(previous, caret());
    }

    @Test void visibleRowDialogCanBeCancelledAndConfirmedWithANonDefaultRow() throws Exception {
        open("| Name | Zahl |\n| --- | --- |\n| Alpha | 2 |");
        go(0);
        String original = markdown();
        duplicateRow(false);
        assertEquals(original, markdown());
        duplicateRow(true);
        assertEquals(original + "\n| Alpha | 2 |", markdown());
    }

    private void duplicateRow(boolean confirm) {
        FxTestUtil.runAndWait(() -> {
            var item = menu.getItems().stream().filter(entry -> "table.duplicateRow".equals(entry.getId()))
                    .findFirst().orElseThrow();
            javafx.application.Platform.runLater(item::fire);
        });
        FxTestUtil.runAndWait(() -> {
            var dialog = Window.getWindows().stream().filter(window -> window != stage && window.isShowing())
                    .map(window -> window.getScene().getRoot()).filter(javafx.scene.control.DialogPane.class::isInstance)
                    .map(javafx.scene.control.DialogPane.class::cast).findFirst().orElseThrow();
            var field = (javafx.scene.control.TextField) dialog.lookup(".text-field");
            assertEquals("1", field.getText());
            field.setText("2");
            var action = confirm ? javafx.scene.control.ButtonType.OK : javafx.scene.control.ButtonType.CANCEL;
            ((javafx.scene.control.Button) dialog.lookupButton(action)).fire();
        });
        FxTestUtil.flushFxEvents();
    }

    @Test void calculationButtonTargetsItsOwnTableWithoutMovingTheCaret() throws Exception {
        open("Text 😀\n\n| Erste |\n| --- |\n| 12 |\n\n| Zweite |\n| --- |\n| 25 |");
        go(1);
        String original = markdown();
        var buttons = FxTestUtil.callAndWait(() -> editor.getControl().lookupAll(".table-calculation-button")
                .stream().map(javafx.scene.control.Button.class::cast)
                .sorted(java.util.Comparator.comparingDouble(button -> button.localToScene(0, 0).getY())).toList());
        assertEquals(2, buttons.size());
        var button = buttons.getLast();
        assertTrue(FxTestUtil.callAndWait(() -> button.isVisible() && button.getGraphic() != null
                && button.getTooltip() != null && !button.getAccessibleText().isBlank()));
        FxTestUtil.runAndWait(() -> {
            var grid = button.getParent().lookup(".table");
            assertTrue(grid.getBoundsInParent().getMaxX() <= button.getBoundsInParent().getMinX(),
                    () -> "Grid " + grid.getBoundsInParent() + ", button " + button.getBoundsInParent());
            assertTrue(button.localToScene(button.getBoundsInLocal()).getMaxX() <= stage.getWidth(),
                    () -> "Button " + button.localToScene(button.getBoundsInLocal()) + ", window " + stage.getWidth());
        });
        GuiTestSupport.click(button, 10, 10);
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var dialog = Window.getWindows().stream().filter(Window::isShowing)
                    .map(window -> window.getScene().getRoot())
                    .filter(javafx.scene.control.DialogPane.class::isInstance)
                    .map(javafx.scene.control.DialogPane.class::cast).findFirst().orElseThrow();
            var spreadsheet = (de.richcalcarea.javafx.SpreadsheetEditor) dialog.getContent();
            assertEquals("Zweite", spreadsheet.grid().getModel().getValue(
                    new de.richcalcarea.core.model.CellAddress(0, 0)).textValue());
            ((javafx.scene.control.Button) dialog.lookupButton(javafx.scene.control.ButtonType.CANCEL)).fire();
        });
        FxTestUtil.flushFxEvents();
        assertEquals(original, markdown());
        assertEquals(1, caret());
    }

    @Test void tableButtonsFollowDocumentAndSceneChanges() throws Exception {
        open("Nur Text");
        var control = editor.getControl();
        String selector = ".table-calculation-button";
        assertNull(FxTestUtil.callAndWait(() -> control.lookup(selector)));
        FxTestUtil.runAndWait(() -> editor.setMarkdown("| Kopf |\n| --- |\n| Inhalt |"));
        GuiTestSupport.pulses();
        assertEquals(1, FxTestUtil.callAndWait(() -> control.lookupAll(selector).size()));
        FxTestUtil.runAndWait(() -> {
            var pane = (VBox) stage.getScene().getRoot();
            pane.getChildren().remove(control);
            pane.getChildren().add(control);
        });
        GuiTestSupport.pulses();
        assertEquals(1, FxTestUtil.callAndWait(() -> control.lookupAll(selector).size()));
        FxTestUtil.runAndWait(() -> editor.setMarkdown("Nur Text"));
        GuiTestSupport.pulses();
        assertNull(FxTestUtil.callAndWait(() -> control.lookup(selector)));
    }

    @Test void pageViewShowsCalculationButton() throws Exception {
        open("| Titel |\n| --- |\n| Inhalt |");
        var pages = FxTestUtil.callAndWait(() -> {
            var view = new com.gluonhq.richtextarea.DocumentView();
            var pane = (VBox) stage.getScene().getRoot();
            pane.getChildren().remove(editor.getControl());
            view.setEditor(editor.getControl());
            view.setPageFormat(editor.getControl().getPageFormat());
            VBox.setVgrow(view, Priority.ALWAYS);
            pane.getChildren().add(view);
            return view;
        });
        GuiTestSupport.awaitCondition(() -> pages.lookup(".page-view .table-calculation-button") != null,
                "The page must display the table action");
        FxTestUtil.runAndWait(() -> {
            var button = (javafx.scene.control.Button) pages.lookup(".page-view .table-calculation-button");
            javafx.application.Platform.runLater(button::fire);
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var dialog = Window.getWindows().stream().filter(Window::isShowing)
                    .map(window -> window.getScene().getRoot())
                    .filter(javafx.scene.control.DialogPane.class::isInstance)
                    .map(javafx.scene.control.DialogPane.class::cast).findFirst().orElseThrow();
            assertInstanceOf(de.richcalcarea.javafx.SpreadsheetEditor.class, dialog.getContent());
            ((javafx.scene.control.Button) dialog.lookupButton(javafx.scene.control.ButtonType.CANCEL)).fire();
        });
        FxTestUtil.flushFxEvents();
    }

    @Test void calculationDialogAppliesFormulaAsOneUndoableEdit() throws Exception {
        open("Einleitung\n\n| Betrag |\n| --- |\n| 12 |");
        int position = FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("12") + 1);
        go(position);
        String original = markdown();
        FxTestUtil.runAndWait(() -> {
            var item = menu.getItems().stream().filter(entry -> "table.openCalculation".equals(entry.getId()))
                    .findFirst().orElseThrow();
            javafx.application.Platform.runLater(item::fire);
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var dialog = Window.getWindows().stream().filter(Window::isShowing)
                    .map(window -> window.getScene().getRoot())
                    .filter(javafx.scene.control.DialogPane.class::isInstance)
                    .map(javafx.scene.control.DialogPane.class::cast).findFirst().orElseThrow();
            var spreadsheet = (de.richcalcarea.javafx.SpreadsheetEditor) dialog.getContent();
            spreadsheet.grid().getModel().setRawInput(new de.richcalcarea.core.model.CellAddress(2, 0), "=A2*2");
            var apply = dialog.getButtonTypes().stream().filter(button -> button.getButtonData().isDefaultButton())
                    .findFirst().orElseThrow();
            ((javafx.scene.control.Button) dialog.lookupButton(apply)).fire();
        });
        FxTestUtil.flushFxEvents();
        assertTrue(markdown().contains("| 24 |"));
        assertTrue(markdown().contains("<!-- richcalcarea:v1 "));
        assertEquals(position, caret());
        FxTestUtil.runAndWait(() -> editor.getControl().getActionFactory().undo().execute(new javafx.event.ActionEvent()));
        FxTestUtil.flushFxEvents();
        assertEquals(original, markdown());
    }

    @Test void menuDisablesTableOperationsOutsideTablesAndMutationsInReadonlyMode() throws Exception {
        open("Text\n\n| Name |\n| --- |\n| Wert |");
        go(1);
        showMenu();
        FxTestUtil.runAndWait(() -> {
            assertFalse(menu.getItems().getFirst().isDisable());
            assertFalse(menu.getItems().getLast().isDisable(), "A new workbook can be inserted in text");
            for (int index = 2; index < menu.getItems().size() - 1; index++)
                if (!(menu.getItems().get(index) instanceof javafx.scene.control.SeparatorMenuItem))
                    assertTrue(menu.getItems().get(index).isDisable(), menu.getItems().get(index).getText());
        });
        GuiTestSupport.key(KeyCode.ESCAPE);
        go(FxTestUtil.callAndWait(() -> editor.getDocumentSnapshot().getText().indexOf("Name")));
        FxTestUtil.runAndWait(() -> editor.getControl().setEditable(false));
        showMenu();
        FxTestUtil.runAndWait(() -> {
            assertFalse(menu.getItems().get(2).isDisable(), "Export remains available for a readonly table");
            assertFalse(menu.getItems().get(3).isDisable(), "Copy remains available for a readonly table");
            assertTrue(menu.getItems().get(7).isDisable(), "Transpose is a mutation");
            assertTrue(menu.getItems().getLast().isDisable());
            assertFalse(menu.getItems().get(menu.getItems().size() - 2).isDisable());
            assertTrue(menu.getItems().getFirst().isDisable());
        });
        GuiTestSupport.key(KeyCode.ESCAPE);
    }
}
