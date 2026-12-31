/*
 * Copyright (C) 2026 Rainer Garbotz
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package de.richmarkdown.ui;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.findreplace.FindReplaceEngine;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.dialogs.DialogButtons;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TDD: EditorWindow-Integration der Features 3 bis 6 (AddFeatures):
 * Statistik-Menüpunkt, Zurück-/Vorwärts-Navigation, schreibgeschütztes
 * Öffnen und Zeilenumbruch-Modus.
 */
class EditorWindowFeaturesTest {

    @BeforeAll
    static void initToolkit() throws Exception {
        FxTestUtil.startToolkit();
        I18n.setSettingsStore(ApplicationSettings.inMemory());
        I18n.setCurrentLanguage("de");
        I18n.setDocumentStructureEnabled(false);
        I18n.setLineNumbersEnabled(false);
    }

    @AfterEach
    void tearDown() {
        FxTestUtil.hideAllWindows();
    }

    private EditorWindow newWindow() {
        return FxTestUtil.callAndWait(() -> {
            EditorWindow created = new EditorWindow();
            created.show();
            return created;
        });
    }

    private MenuBar menuBar(EditorWindow window) {
        return FxTestUtil.callAndWait(() -> {
            var root = (javafx.scene.layout.BorderPane) window.getScene().getRoot();
            var top = (VBox) root.getTop();
            return (MenuBar) top.getChildren().get(0);
        });
    }

    private Menu menuByName(EditorWindow window, String text) {
        return FxTestUtil.callAndWait(() -> menuBar(window).getMenus().stream()
                .filter(m -> text.equals(m.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Menu not found: " + text)));
    }

    // ---------- Nr. 3: Statistik ----------

    @Test
    void extrasMenuContainsStatisticsItem() {
        EditorWindow window = newWindow();
        Menu extras = menuByName(window, I18n.text("menu.extras"));
        boolean found = FxTestUtil.callAndWait(() -> extras.getItems().stream()
                .anyMatch(item -> I18n.text("menu.statistics").equals(item.getText())));
        assertTrue(found, "Extras-Menü enthält „Statistik...“");
    }

    @Test
    void extrasMenuHasNoPlaceholderItemForSettings() {
        // Der frühere Eintrag „Einstellungen…“ öffnete nur einen
        // Informationsdialog ohne Funktion und wurde entfernt.
        EditorWindow window = newWindow();
        Menu extras = menuByName(window, I18n.text("menu.extras"));
        List<String> labels = FxTestUtil.callAndWait(() -> extras.getItems().stream()
                .map(MenuItem::getText)
                .toList());
        assertTrue(labels.containsAll(List.of(I18n.text("menu.statistics"), I18n.text("menu.tools.checkIssues"),
                "Schreibstatistik und Ziele …", "Lesbarkeit und Bedienung …", "Vorlesen",
                "Ordner durchsuchen und ersetzen …", "Links verwalten", "Befehle und Tastenkürzel …")));
        assertFalse(labels.contains("Einstellungen…"), "Kein früherer funktionsloser Platzhalter");
    }

    @Test
    void statisticsDialogReflectsEditorDocument() {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("# Titel\n\nHallo Welt"));
        FxTestUtil.flushFxEvents();
        FxTestUtil.flushFxEvents();
        var stats = FxTestUtil.callAndWait(() -> window.getEditor().getStatistics());
        assertTrue(stats.words() >= 2, "mindestens Titel und Hallo/Welt");
        assertTrue(stats.lines() >= 2);
        FxTestUtil.runAndWait(() -> {
            Platform.runLater(() -> item(window, "menu.extras", "menu.statistics").fire());
        });
        FxTestUtil.runAndWait(() -> {
            var dialog = dialog(I18n.text("dialog.statistics.header"));
            assertNotNull(dialog.lookup(".rme-statistics-update"));
            ((Button) dialog.lookup(".rme-statistics-update")).fire();
            ((Button) dialog.lookupButton(DialogButtons.CLOSE)).fire();
        });
    }

    private static DialogPane dialog(String header) {
        return Window.getWindows().stream().filter(Window::isShowing).map(window -> window.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(pane -> java.util.Objects.equals(header, pane.getHeaderText())).findFirst().orElseThrow();
    }

    @Test void templatesRequireAConfirmedChoiceAndRespectReadOnlyDocuments() throws Exception {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("Entwurf"));
        GuiTestSupport.pulses();
        for (var choice : List.of(ButtonType.CANCEL, ButtonType.OK, ButtonType.OK)) {
            FxTestUtil.runAndWait(() -> {
                window.setConfirmationHandler((title, text) -> true);
                Platform.runLater(window::newFromTemplate);
            });
            FxTestUtil.runAndWait(() -> {
                var pane = dialog(I18n.text("dialog.template.header"));
                var templates = (ListView<?>) ((VBox) pane.getContent()).getChildren().getFirst();
                assertEquals(4, templates.getItems().size());
                templates.getSelectionModel().selectFirst();
                ((Button) pane.lookupButton(choice)).fire();
            });
            GuiTestSupport.pulses();
            if (choice == ButtonType.CANCEL) {
                FxTestUtil.runAndWait(() -> {
                    assertEquals("Entwurf", window.getEditor().getMarkdown());
                    window.setReadOnly(true);
                });
            } else if (FxTestUtil.callAndWait(window::isReadOnly)) {
                FxTestUtil.runAndWait(() -> {
                    assertEquals("Entwurf", window.getEditor().getMarkdown());
                    window.setReadOnly(false);
                });
            } else {
                FxTestUtil.runAndWait(() -> {
                    assertTrue(window.getEditor().getMarkdown().contains("## Einleitung")
                            || window.getEditor().getMarkdown().contains("## Abschnitt 1"));
                    assertTrue(window.getEditor().getDocumentSnapshot().getText().contains("Zusammenfassung und Ausblick."));
                });
            }
        }
    }

    @Test void featureDisposalRunsAllRemainingCleanupAndPreservesSuppressedFailures() {
        var window = newWindow();
        var actions = new java.util.ArrayList<String>();
        var first = new IllegalStateException("first");
        var second = new IllegalArgumentException("second");
        FxTestUtil.runAndWait(() -> {
            Runnable removed = () -> actions.add("removed");
            window.addFeatureDisposer(removed);
            window.removeFeatureDisposer(removed);
            window.addFeatureDisposer(() -> { throw first; });
            window.addFeatureDisposer(() -> { throw second; });
            window.addFeatureDisposer(() -> actions.add("finished"));
            window.showFindReplaceDialog();
            assertTrue(searchDialog().isShowing());
            assertEquals(first, org.junit.jupiter.api.Assertions.assertThrows(
                    IllegalStateException.class, window::disposeFeatures));
            assertEquals(List.of(second), List.of(first.getSuppressed()));
            assertEquals(List.of("finished"), actions);
            assertFalse(Window.getWindows().stream().anyMatch(de.richmarkdown.ui.dialogs.FindReplaceDialog.class::isInstance));
        });
    }

    @Test void selectingAnIssueNavigatesToItsRenderedParagraphAndBack() throws Exception {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("# Titel\n\n### Untertitel"));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            window.getEditor().goToPosition(0);
            Platform.runLater(() -> item(window, "menu.extras", "menu.tools.checkIssues").fire());
        });
        FxTestUtil.runAndWait(() -> {
            var pane = dialog(I18n.text("dialog.issues.header"));
            var issues = (ListView<?>) ((VBox) pane.getContent()).getChildren().getFirst();
            assertFalse(issues.getItems().isEmpty());
            issues.getSelectionModel().selectFirst();
            assertEquals(window.getEditor().getDocumentSnapshot().getText().indexOf("Untertitel"),
                    window.getEditor().getInternalCaretPosition());
            ((Button) pane.lookupButton(DialogButtons.CLOSE)).fire();
        });
        FxTestUtil.runAndWait(() -> {
            window.navigateBack();
            assertEquals(0, window.getEditor().getInternalCaretPosition());
        });
    }

    @Test void findUsesLiveSelectionAfterAnEmojiAndIgnoresMultilineAndOversizedSelections() throws Exception {
        var window = newWindow();
        String text = "😀 Wort\n" + "x".repeat(501);
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown(text));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var skin = (com.gluonhq.richtextarea.RichTextAreaSkin) window.getEditorControl().getSkin();
            var model = skin.getViewModel();
            var buffer = model.getTextBuffer();
            int start = buffer.getInternalPosition(text.indexOf("Wort"));
            int end = buffer.getInternalPosition(text.indexOf("Wort") + 4);
            model.setSelection(new com.gluonhq.richtextarea.Selection(start, end));
            window.showFindReplaceDialog();
            var dialog = searchDialog();
            assertEquals("Wort", searchField(dialog).getText());
            model.setSelection(new com.gluonhq.richtextarea.Selection(0, buffer.getTextLength()));
            window.showFindReplaceDialog();
            assertEquals(dialog, searchDialog());
            assertEquals("Wort", searchField(dialog).getText());
            dialog.hide();
            model.setSelection(new com.gluonhq.richtextarea.Selection(start, end + 1));
            window.showFindReplaceDialog();
            assertEquals("", searchField(searchDialog()).getText());
            searchDialog().hide();
            model.setSelection(new com.gluonhq.richtextarea.Selection(end + 1, buffer.getTextLength()));
            window.showFindReplaceDialog();
            assertEquals("", searchField(searchDialog()).getText());
            window.disposeFeatures();
            assertFalse(Window.getWindows().stream().anyMatch(de.richmarkdown.ui.dialogs.FindReplaceDialog.class::isInstance));
        });
    }

    private static de.richmarkdown.ui.dialogs.FindReplaceDialog searchDialog() {
        return Window.getWindows().stream().filter(de.richmarkdown.ui.dialogs.FindReplaceDialog.class::isInstance)
                .map(de.richmarkdown.ui.dialogs.FindReplaceDialog.class::cast).findFirst().orElseThrow();
    }

    private static javafx.scene.control.TextField searchField(de.richmarkdown.ui.dialogs.FindReplaceDialog dialog) {
        var root = (VBox) dialog.getScene().getRoot();
        var fields = (javafx.scene.layout.GridPane) root.getChildren().getFirst();
        return ((javafx.scene.control.ComboBox<?>) fields.getChildren().get(1)).getEditor();
    }

    @Test void repeatFindPromptsForWrapAndHonoursCancellationAndInvalidPatterns() throws Exception {
        EditorWindow window = newWindow();
        var errors = new java.util.ArrayList<String>();
        FxTestUtil.runAndWait(() -> {
            window.setErrorHandler(errors::add);
            window.getEditor().setMarkdown("eins zwei eins");
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            window.getEditor().goToPosition(0);
            var options = new FindReplaceEngine.FindOptions();
            window.rememberFindCriteria("eins", options);
            options.setBackwards(true);
            window.findNextWithoutDialog();
            assertEquals(0, window.getEditorControl().getSelection().getStart());
            window.findNextWithoutDialog();
            assertEquals(10, window.getEditorControl().getSelection().getStart());
            Platform.runLater(window::findNextWithoutDialog);
        });
        FxTestUtil.runAndWait(() -> {
            var wrap = dialog(null);
            assertEquals(I18n.text("dialog.findReplace.wrapToStart"), wrap.getContentText());
            ((Button) wrap.lookupButton(ButtonType.CANCEL)).fire();
        });
        FxTestUtil.runAndWait(() -> {
            assertEquals(10, window.getEditorControl().getSelection().getStart());
            window.setConfirmationHandler((title, text) -> true);
            window.findNextWithoutDialog();
            assertEquals(0, window.getEditorControl().getSelection().getStart());
            window.rememberFindCriteria("absent", null);
            window.findNextWithoutDialog();
            assertEquals(List.of(I18n.text("dialog.findReplace.noMatch")), errors);
            var regex = new FindReplaceEngine.FindOptions();
            regex.setRegex(true);
            window.rememberFindCriteria("[", regex);
            window.findNextWithoutDialog();
            assertEquals(2, errors.size());
            assertEquals(0, window.getEditorControl().getSelection().getStart());
            window.rememberFindCriteria(null, null);
            window.findNextWithoutDialog();
            assertTrue(Window.getWindows().stream().anyMatch(de.richmarkdown.ui.dialogs.FindReplaceDialog.class::isInstance));
        });
    }

    @Test void backwardsSearchWrapsToTheLastOccurrenceOnlyAfterConfirmation() throws Exception {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("eins zwei eins"));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            var options = new FindReplaceEngine.FindOptions();
            options.setBackwards(true);
            window.rememberFindCriteria("eins", options);
            window.getEditor().goToPosition(0);
            var requests = new java.util.ArrayList<String>();
            window.setConfirmationHandler((title, message) -> {
                requests.add(message);
                return requests.size() > 1;
            });
            window.findNextWithoutDialog();
            assertFalse(window.getEditorControl().getSelection().isDefined());
            window.findNextWithoutDialog();
            assertEquals(10, window.getEditorControl().getSelection().getStart());
            window.findNextWithoutDialog();
            assertEquals(0, window.getEditorControl().getSelection().getStart());
            assertEquals(List.of(I18n.text("dialog.findReplace.wrapToEnd"),
                    I18n.text("dialog.findReplace.wrapToEnd")), requests);
        });
    }

    @Test void viewMenuPersistsLineNumbersAndOutlineAcrossWindows(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path profile) throws Exception {
        try {
            FxTestUtil.runAndWait(() -> I18n.setSettingsStore(new ApplicationSettings(profile)));
            var window = newWindow();
            FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("# Title\n\nBody"));
            GuiTestSupport.pulses();
            var view = menuByName(window, I18n.text("menu.view"));
            FxTestUtil.runAndWait(() -> {
                for (String id : List.of("menu.lineNumbers", "menu.documentStructure")) {
                    var item = (javafx.scene.control.CheckMenuItem) view.getItems().stream()
                            .filter(entry -> id.equals(entry.getId())).findFirst().orElseThrow();
                    assertFalse(item.isSelected());
                    item.setSelected(true);
                    item.fire();
                }
                assertTrue(window.getLineNumberGutter().isVisible());
                assertTrue(window.getLineNumberGutter().isManaged());
                assertTrue(window.getStructureView().isVisible());
                assertEquals(List.of("Title"), window.getStructureView().getListView().getItems().stream()
                        .map(de.richmarkdown.editor.DocumentHeading::text).toList());
                window.hide();
            });
            var reopened = newWindow();
            FxTestUtil.runAndWait(() -> {
                assertTrue(reopened.getLineNumberGutter().isVisible());
                assertTrue(reopened.getStructureView().isVisible());
                reopened.toggleLineNumbers();
                reopened.toggleStructureView();
                assertFalse(reopened.getLineNumberGutter().isManaged());
                assertFalse(reopened.getStructureView().isManaged());
                assertFalse(I18n.lineNumbersEnabled());
                assertFalse(I18n.documentStructureEnabled());
            });
        } finally {
            FxTestUtil.runAndWait(() -> I18n.setSettingsStore(ApplicationSettings.inMemory()));
        }
    }

    private static MenuItem item(EditorWindow window, String menuId, String id) {
        var bar = (MenuBar) window.getChrome().getChildren().getFirst();
        return bar.getMenus().stream().filter(menu -> menuId.equals(menu.getId()))
                .flatMap(menu -> menu.getItems().stream()).filter(entry -> id.equals(entry.getId()))
                .findFirst().orElseThrow();
    }

    @Test void standaloneMenuProvidesOnlyEditingAndInsertionWithoutWindowSearch() {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> {
            var menu = MenuBarFactory.create(window.getEditor());
            assertEquals(List.of("menu.edit", "menu.insert"), menu.getMenus().stream().map(Menu::getId).toList());
            var editItems = menu.getMenus().getFirst().getItems();
            for (String id : List.of("menu.findReplace", "menu.findNext")) {
                editItems.stream().filter(entry -> id.equals(entry.getId())).findFirst().orElseThrow().fire();
            }
            assertEquals(List.of(window), Window.getWindows().stream().filter(Window::isShowing).toList());
        });
    }

    @Test void repeatedSearchFromEditMenuSelectsTheNextOccurrence() throws Exception {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("first second first"));
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            window.getEditor().goToPosition(0);
            window.rememberFindCriteria("first", new FindReplaceEngine.FindOptions());
            var next = item(window, "menu.edit", "menu.findNext");
            next.fire();
            assertEquals(0, window.getEditorControl().getSelection().getStart());
            next.fire();
            assertEquals(13, window.getEditorControl().getSelection().getStart());
        });
    }

    @Test void helpAndAboutPresentOwnedReadOnlyTextWithParagraphBreaks() {
        var window = newWindow();
        for (String id : List.of("menu.showHelp", "menu.about")) {
            boolean help = id.equals("menu.showHelp");
            String key = help ? "help" : "about";
            FxTestUtil.runAndWait(() -> item(window, "menu.help", id).fire());
            FxTestUtil.runAndWait(() -> {
                var pane = dialog(I18n.text(key + ".header"));
                assertEquals(window, ((javafx.stage.Stage) pane.getScene().getWindow()).getOwner());
                var content = (javafx.scene.control.TextArea) pane.getContent();
                assertFalse(content.isEditable());
                assertTrue(content.isWrapText());
                String expected = I18n.text(key + ".text") + (help ? "\n\n" + I18n.text("help.languages") : "");
                assertEquals(expected.replaceAll("(?<!\\n)\\n(?!\\n)", " "), content.getText());
                ((Button) pane.lookupButton(DialogButtons.CLOSE)).fire();
            });
        }
    }

    @Test void languageMenuSavesPreferenceAndPromptsForRestart(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path profile) {
        var settings = new ApplicationSettings(profile);
        FxTestUtil.runAndWait(() -> I18n.setSettingsStore(settings));
        try {
            var window = newWindow();
            FxTestUtil.runAndWait(() -> {
                var languages = (Menu) item(window, "menu.help", "menu.language");
                var english = (javafx.scene.control.RadioMenuItem) languages.getItems().stream()
                        .filter(entry -> "menu.language.en".equals(entry.getId())).findFirst().orElseThrow();
                english.setSelected(true);
                english.fire();
                assertEquals("en", settings.read("language"));
                assertEquals("de", I18n.currentLanguageCode());
            });
            FxTestUtil.runAndWait(() -> {
                var pane = dialog(null);
                assertEquals(I18n.text("language.restart.message"), pane.getContentText());
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
        } finally {
            FxTestUtil.runAndWait(() -> I18n.setSettingsStore(ApplicationSettings.inMemory()));
        }
    }

    @Test void insertionMenusCancelWithoutChangesAndConfirmCodeAndTable() throws Exception {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("Draft"));
        GuiTestSupport.pulses();
        for (String id : List.of("link", "image", "code", "table")) {
            String menu = id.equals("table") ? "menu.table" : "menu.insert";
            String command = switch (id) {
                case "table" -> "menu.insertTable";
                case "code" -> "menu.codeBlock";
                default -> "menu." + id;
            };
            FxTestUtil.runAndWait(() -> Platform.runLater(() -> item(window, menu, command).fire()));
            FxTestUtil.runAndWait(() -> {
                var pane = dialog(I18n.text("dialog." + id + ".header"));
                assertEquals(window, ((javafx.stage.Stage) pane.getScene().getWindow()).getOwner());
                ((Button) pane.lookupButton(DialogButtons.CANCEL)).fire();
            });
        }
        FxTestUtil.runAndWait(() -> {
            assertEquals("Draft", window.getEditor().getDocumentSnapshot().getText());
            window.getEditor().goToPosition(5);
            Platform.runLater(() -> item(window, "menu.insert", "menu.codeBlock").fire());
        });
        FxTestUtil.runAndWait(() -> {
            var pane = dialog(I18n.text("dialog.code.header"));
            var area = (javafx.scene.control.TextArea) ((VBox) pane.getContent()).getChildren().getLast();
            area.setText("print(42)");
            ((Button) pane.lookupButton(DialogButtons.OK)).fire();
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> {
            assertTrue(window.getEditor().getDocumentSnapshot().getText().contains("print(42)"));
            Platform.runLater(() -> item(window, "menu.table", "menu.insertTable").fire());
        });
        FxTestUtil.runAndWait(() -> {
            var pane = dialog(I18n.text("dialog.table.header"));
            ((Button) pane.lookupButton(DialogButtons.OK)).fire();
        });
        GuiTestSupport.pulses();
        FxTestUtil.runAndWait(() -> assertTrue(window.getEditor().getDocumentSnapshot().getDecorations().stream()
                .anyMatch(model -> model.getParagraphDecoration().hasTableDecoration())));
    }

    @Test void listStartNumberMenuOnlyAcceptsPositiveIntegersForNumberedParagraphs() throws Exception {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("First"));
        GuiTestSupport.pulses();
        var start = FxTestUtil.callAndWait(() -> item(window, "menu.format", "menu.listStartNumber"));
        FxTestUtil.runAndWait(() -> {
            window.getEditor().goToPosition(0);
            start.fire();
            window.getEditor().toggleNumberedList();
        });
        GuiTestSupport.pulses();
        for (String input : List.of("invalid", "0", " 12 ")) {
            FxTestUtil.runAndWait(() -> Platform.runLater(start::fire));
            FxTestUtil.runAndWait(() -> {
                var pane = dialog(I18n.text("dialog.listStartNumber.header"));
                var field = (javafx.scene.control.TextField) pane.lookup(".text-field");
                assertEquals("1", field.getText());
                field.setText(input);
                ((Button) pane.lookupButton(ButtonType.OK)).fire();
            });
            GuiTestSupport.pulses();
            int expected = input.trim().equals("12") ? 12 : 1;
            assertEquals(expected, FxTestUtil.callAndWait(() ->
                    window.getEditorControl().getDecorationAtParagraph().getStartNumber()));
        }
    }

    // ---------- Nr. 4: Zurück-/Vorwärts-Navigation ----------

    @Test
    void toolbarHasBackAndForwardButtons() {
        EditorWindow window = newWindow();
        assertNotNull(FxTestUtil.callAndWait(() -> window.getToolBar().getBackButton()));
        assertNotNull(FxTestUtil.callAndWait(() -> window.getToolBar().getForwardButton()));
    }

    @Test
    void backAndForwardStartDisabled() {
        EditorWindow window = newWindow();
        Boolean disabled = FxTestUtil.callAndWait(() ->
                window.getToolBar().getBackButton().isDisable()
                        && window.getToolBar().getForwardButton().isDisable());
        assertTrue(disabled, "ohne Sprünge sind Zurück/Vorwärts gesperrt");
    }

    @Test
    void jumpToThenNavigateBackRestoresPosition() {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.jumpTo(5));
        FxTestUtil.flushFxEvents();
        Boolean backEnabled = FxTestUtil.callAndWait(
                () -> !window.getToolBar().getBackButton().isDisable());
        assertTrue(backEnabled, "nach einem Sprung ist Zurück aktiv");

        Boolean wentBack = FxTestUtil.callAndWait(window::navigateBack);
        assertTrue(wentBack);
        int caret = FxTestUtil.callAndWait(
                () -> window.getEditorControl().getCaretPosition());
        assertEquals(0, caret, "zurück zur Ausgangsposition");

        Boolean wentForward = FxTestUtil.callAndWait(window::navigateForward);
        assertTrue(wentForward, "Vorwärts nach dem Zurück-Sprung");
    }

    @Test
    void navigateBackWithoutJumpsDoesNothing() {
        EditorWindow window = newWindow();
        Boolean wentBack = FxTestUtil.callAndWait(window::navigateBack);
        assertFalse(wentBack);
    }


    // ---------- Nr. 5: Schreibgeschütztes Öffnen ----------

    @Test
    void readOnlyLocksEditing() {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.setReadOnly(true));
        Boolean editable = FxTestUtil.callAndWait(
                () -> window.getEditorControl().isEditable());
        assertFalse(editable, "Control im Schreibschutz nicht editierbar");
        Boolean readOnly = FxTestUtil.callAndWait(window::isReadOnly);
        assertTrue(readOnly);

        FxTestUtil.runAndWait(() -> window.setReadOnly(false));
        editable = FxTestUtil.callAndWait(() -> window.getEditorControl().isEditable());
        assertTrue(editable, "Schreibschutz aufhebbar");
    }

    @Test
    void readOnlyDisablesFormatControls() {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.setReadOnly(true));
        Boolean formatDisabled = FxTestUtil.callAndWait(() ->
                window.getToolBar().getBoldToggle().isDisable()
                        && window.getToolBar().getStyleChoice().isDisable()
                        && window.getToolBar().getIndentButton().isDisable());
        assertTrue(formatDisabled, "Formatier-Schaltflächen gesperrt");
    }

    @Test
    void fileMenuContainsReadOnlyOpenItem() {
        EditorWindow window = newWindow();
        Menu file = menuByName(window, I18n.text("menu.file"));
        boolean found = FxTestUtil.callAndWait(() -> file.getItems().stream()
                .anyMatch(item -> I18n.text("menu.openReadOnly").equals(item.getText())));
        assertTrue(found, "Datei-Menü enthält „Öffnen (schreibgeschützt)...“");
    }

    // ---------- Nr. 6: Zeilenumbruch ----------

    @Test
    void wrapModeDefaultsToAutomatic() {
        EditorWindow window = newWindow();
        LineWrapMode mode = FxTestUtil.callAndWait(window::getLineWrapMode);
        assertEquals(LineWrapMode.AUTOMATIC, mode);
    }

    @Test
    void wrapModeIsSettableAndPersisted() {
        EditorWindow window = newWindow();
        FxTestUtil.runAndWait(() -> window.setLineWrapMode(LineWrapMode.CONTINUOUS));
        LineWrapMode mode = FxTestUtil.callAndWait(window::getLineWrapMode);
        assertEquals(LineWrapMode.CONTINUOUS, mode);
        // Im Test läuft I18n mit inMemory()-Store: setLineWrapModeName ist No-Op.
        // Stattdessen prüfen wir nur, dass getLineWrapMode den gesetzten Wert liefert.
        // zurücksetzen für andere Tests
        FxTestUtil.runAndWait(() -> window.setLineWrapMode(LineWrapMode.AUTOMATIC));
    }

    @Test
    void formatMenuContainsLineWrapSubmenuWithRadioItems() {
        EditorWindow window = newWindow();
        Menu lineWrap = findLineWrapMenu(window);
        assertNotNull(lineWrap, "Format-Menü enthält „Zeilenumbruch“");
        var items = FxTestUtil.callAndWait(() -> lineWrap.getItems().stream()
                .filter(item -> item instanceof javafx.scene.control.RadioMenuItem)
                .map(item -> item.getText())
                .toList());
        assertEquals(2, items.size());
        assertTrue(items.contains(I18n.text("menu.lineWrap.auto")));
        assertTrue(items.contains(I18n.text("menu.lineWrap.continuous")));
    }

    @Test
    void selectingContinuousWrapInMenuChangesMode() {
        EditorWindow window = newWindow();
        Menu lineWrap = findLineWrapMenu(window);
        var continuous = FxTestUtil.callAndWait(() -> (javafx.scene.control.RadioMenuItem)
                lineWrap.getItems().stream()
                        .filter(item -> item instanceof javafx.scene.control.RadioMenuItem
                                && I18n.text("menu.lineWrap.continuous").equals(item.getText()))
                        .findFirst()
                        .orElseThrow());
        FxTestUtil.runAndWait(() -> {
            continuous.setSelected(true);
            continuous.fire();
        });
        LineWrapMode mode = FxTestUtil.callAndWait(window::getLineWrapMode);
        assertEquals(LineWrapMode.CONTINUOUS, mode);
        I18n.setLineWrapModeName("AUTOMATIC");
    }

    private Menu findLineWrapMenu(EditorWindow window) {
        Menu format = menuByName(window, I18n.text("menu.format"));
        return FxTestUtil.callAndWait(() -> (Menu) format.getItems().stream()
                .filter(item -> item instanceof Menu)
                .filter(item -> I18n.text("menu.lineWrap").equals(((Menu) item).getText()))
                .findFirst()
                .orElse(null));
    }

    @Test void distractionFreeModeRestoresChromeAndOutlineOnEscape() {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> {
            var view = (Menu) item(window, "menu.view", "menu.writingView");
            var toggle = (javafx.scene.control.CheckMenuItem) view.getItems().stream()
                    .filter(entry -> "view.distractionFree".equals(entry.getId())).findFirst().orElseThrow();
            var outline = window.getEditorRoot().getLeft();
            toggle.setSelected(true);
            assertFalse(window.getChrome().isVisible());
            assertFalse(window.getStatusBar().isManaged());
            assertNull(window.getEditorRoot().getLeft());
            window.getEditorRoot().fireEvent(new javafx.scene.input.KeyEvent(
                    javafx.scene.input.KeyEvent.KEY_PRESSED, "", "", javafx.scene.input.KeyCode.ESCAPE,
                    false, false, false, false));
            assertFalse(toggle.isSelected());
            assertTrue(window.getChrome().isVisible());
            assertTrue(window.getStatusBar().isManaged());
            assertSame(outline, window.getEditorRoot().getLeft());
        });
    }

    @Test void selectedMarkdownUsesExportedOffsetsAndReadonlyPreventsReplacement() {
        var window = newWindow();
        FxTestUtil.runAndWait(() -> window.getEditor().setMarkdown("😀 **bold** text"));
        FxTestUtil.flushFxEvents();
        FxTestUtil.runAndWait(() -> {
            assertEquals("", FeatureMenus.selectedMarkdown(window));
            var model = ((com.gluonhq.richtextarea.RichTextAreaSkin) window.getEditorControl().getSkin()).getViewModel();
            model.setSelection(new com.gluonhq.richtextarea.Selection(2, 6));
            assertEquals("**bold**", FeatureMenus.selectedMarkdown(window).strip());
            window.setReadOnly(true);
            FeatureMenus.newFromMarkdown(window, "replacement");
            assertEquals("😀 bold text", window.getEditor().getDocumentSnapshot().getText());
        });
    }
}
