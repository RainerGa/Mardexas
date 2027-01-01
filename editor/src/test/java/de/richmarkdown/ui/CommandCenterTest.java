package de.richmarkdown.ui;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import java.nio.file.Path;
import javafx.scene.control.*;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyCombination;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CommandCenterTest {
    @TempDir Path directory;
    private EditorWindow window;
    private CommandCenter center;
    private MenuItem alpha, beta, copy;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() {
        I18n.setSettingsStore(new ApplicationSettings(directory));
        FxTestUtil.runAndWait(() -> {
            window = new EditorWindow();
            alpha = new MenuItem("Alpha"); alpha.setId("test.alpha");
            beta = new MenuItem("Beta"); beta.setId("test.beta");
            copy = new MenuItem("Copy"); copy.setId("menu.copy");
            Menu menu = new Menu("Commands"); menu.getItems().addAll(alpha, beta, copy);
            center = new CommandCenter(window, new MenuBar(menu));
        });
    }
    @AfterEach void cleanup() { FxTestUtil.runAndWait(() -> { window.disposeFeatures(); window.close(); }); I18n.setSettingsStore(ApplicationSettings.inMemory()); }
    private CommandCenter.Command command(String query) { return center.matching(query).getFirst(); }
    @Test void movementShortcutsRespectPersonalBindingsAndRestoreDefault() {
        FxTestUtil.runAndWait(() -> {
            var commands = new CommandCenter(window, window.getCommandRegistry());
            var move = commands.matching("").stream().filter(c -> c.id().equals("edit.moveColumnLeft")).findFirst().orElseThrow();
            var original = KeyCombination.keyCombination("Alt+Shift+Left");
            assertEquals(original, move.item().getAccelerator());
            commands.assignShortcut(move, "Shortcut+Alt+K");
            assertEquals(KeyCombination.keyCombination("Shortcut+Alt+K"), move.item().getAccelerator());
            commands.assignShortcut(move, "");
            assertNull(move.item().getAccelerator());
            commands.resetShortcut(move);
            assertEquals(original, move.item().getAccelerator());
        });
    }

    @Test void searchShortcutAndPinPersistOutsideDocument() {
        FxTestUtil.runAndWait(() -> {
            assertEquals(1, center.matching("ALPHA").size());
            var command = command("Alpha");
            center.assignShortcut(command, "Shortcut+Alt+K");
            assertEquals(KeyCombination.keyCombination("Shortcut+Alt+K"), alpha.getAccelerator());
            assertEquals(alpha.getAccelerator().getName(), I18n.preference("shortcut.test.alpha", ""));
            center.pin(command, true); assertTrue(center.isPinned(command));
            var toolbar = (javafx.scene.layout.HBox) window.getChrome().getChildren().getLast();
            assertTrue(toolbar.isManaged());
            Button button = (Button) toolbar.getChildren().getFirst(); assertNotNull(button.getTooltip());
            alpha.setDisable(true); assertTrue(button.isDisable());
            center.pin(command, false); assertFalse(toolbar.isManaged());
            center.assignShortcut(command, ""); assertNull(alpha.getAccelerator());
            assertFalse(window.getEditor().isModified());
        });
    }
    @Test void hiddenFavoritesAndSearchReleaseTheirSpace() {
        FxTestUtil.runAndWait(() -> {
            var command = command("Alpha");
            center.pin(command, true);
            var bar = (javafx.scene.layout.HBox) window.getChrome().getChildren().getLast();
            Button button = (Button) bar.getChildren().getFirst();
            alpha.setVisible(false);
            assertTrue(center.matching("Alpha").isEmpty());
            assertFalse(button.isVisible()); assertFalse(button.isManaged());
            assertFalse(bar.isVisible()); assertFalse(bar.isManaged());
            assertFalse(center.execute(command));
            alpha.setVisible(true);
            assertEquals(1, center.matching("Alpha").size()); assertTrue(bar.isManaged());
        });
    }

    @Test void rejectsCollisionsReservedAndMalformedShortcuts() {
        FxTestUtil.runAndWait(() -> {
            var a = command("Alpha"); var b = command("Beta");
            center.assignShortcut(a, "Shortcut+Alt+K");
            assertThrows(IllegalArgumentException.class, () -> center.assignShortcut(b, "Shortcut+Alt+K"));
            for (String key : new String[]{"Shortcut+A", "Shortcut+C", "Shortcut+X", "Shortcut+V", "Shortcut+Z", "Shortcut+Y", "Shortcut+Shift+Z", "Shortcut+T", "Shortcut+Shift+T", "Shortcut+W", "Ctrl+Tab", "Ctrl+Shift+Tab", "Shortcut+Shift+P"}) {
                assertThrows(IllegalArgumentException.class, () -> center.assignShortcut(b, key), key);
            }
            assertThrows(IllegalArgumentException.class, () -> center.assignShortcut(b, "not a shortcut"));
            center.assignShortcut(command("Copy"), "Shortcut+C");
            assertEquals(KeyCombination.keyCombination("Shortcut+C"), copy.getAccelerator());
            assertNull(beta.getAccelerator());
        });
    }
    @Test void shortcutOpensPaletteAndSelectedCommandCanBeCustomizedAndRun() {
        FxTestUtil.runAndWait(() -> {
            window.show();
            // The window and the standalone menu fixture both bind the palette shortcut.
            window.getCommandRegistry().close();
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            alpha.setOnAction(event -> calls.incrementAndGet());
            boolean mac = System.getProperty("os.name").startsWith("Mac");
            window.getEditorRoot().fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.P,
                    true, !mac, false, mac));
            var pane = palette();
            var paletteWindow = pane.getScene().getWindow();
            try {
                var controls = ((VBox) pane.getContent()).getChildren();
                var filter = (TextField) controls.get(0);
                var list = (ListView<?>) controls.get(1);
                var shortcut = (TextField) controls.get(2);
                var assign = (Button) controls.get(3);
                var reset = (Button) controls.get(4);
                var favorite = (CheckBox) controls.get(5);
                var run = (Button) controls.get(6);
                filter.setText("unknown");
                assertTrue(list.getItems().isEmpty());
                run.fire();
                assertEquals(0, calls.get());
                filter.setText("ALPHA");
                assertEquals(java.util.List.of(command("Alpha")), list.getItems());
                list.getSelectionModel().selectFirst();
                assertTrue(reset.isDisabled());
                assertFalse(favorite.isSelected());
                favorite.fire();
                assertTrue(center.isPinned(command("Alpha")));
                shortcut.setText("Shortcut+Alt+K");
                assign.fire();
                assertEquals(KeyCombination.keyCombination("Shortcut+Alt+K"), alpha.getAccelerator());
                list.getSelectionModel().clearSelection();
                assertEquals("", shortcut.getText());
                list.getSelectionModel().selectFirst();
                assertEquals(alpha.getAccelerator().getName(), shortcut.getText());
                assertTrue(favorite.isSelected());
                alpha.setDisable(true);
                run.fire();
                assertEquals(0, calls.get());
                alpha.setDisable(false);
                run.fire();
                assertEquals(1, calls.get());
                assertFalse(paletteWindow.isShowing());
            } finally {
                if (paletteWindow.isShowing()) ((Button) pane.lookupButton(ButtonType.CLOSE)).fire();
            }
        });
    }

    private DialogPane palette() {
        return Window.getWindows().stream().map(stage -> stage.getScene().getRoot())
                .filter(DialogPane.class::isInstance).map(DialogPane.class::cast)
                .filter(candidate -> candidate.getContent() instanceof VBox box
                        && box.lookup(".list-view") != null && box.lookup(".check-box") != null)
                .findFirst().orElseThrow();
    }

    @Test void pluginShortcutRequiresAStandardLetterOrDigitBinding() {
        FxTestUtil.runAndWait(() -> {
            window.show();
            MenuItem plugin = new MenuItem("Export");
            plugin.setId("plugin.test.export");
            var commands = new CommandCenter(window, new MenuBar(new Menu("Plugin", null, plugin)));
            var export = commands.matching("Export").getFirst();
            assertThrows(IllegalArgumentException.class, () -> commands.assignShortcut(export, "Shortcut+Alt+K"));
            assertThrows(IllegalArgumentException.class, () -> commands.assignShortcut(export, "Shortcut+F7"));
            assertEquals("", I18n.preference("shortcut.plugin.test.export", ""));
            commands.assignShortcut(export, "Shortcut+Shift+K");
            assertEquals(KeyCombination.keyCombination("Shortcut+Shift+K").getName(),
                    I18n.preference("shortcut.plugin.test.export", ""));
            commands.show();
            var pane = palette();
            try {
                var controls = ((VBox) pane.getContent()).getChildren();
                ((ListView<?>) controls.get(1)).getSelectionModel().selectFirst();
                var reset = (Button) controls.get(4);
                assertFalse(reset.isDisabled());
                reset.fire();
                assertEquals("@default", I18n.preference("shortcut.plugin.test.export", ""));
            } finally {
                ((Button) pane.lookupButton(ButtonType.CLOSE)).fire();
            }
        });
    }

    @Test void profileSnapshotIsImmutableAndReadsCurrentValues() {
        I18n.setPreference("test", "value");
        var snapshot = I18n.preferences();
        assertEquals("value", snapshot.get("test"));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.put("bad", "value"));
        I18n.setPreference("test", "changed"); assertEquals("value", snapshot.get("test"));
    }
    @Test void featureIdsAndStoredShortcutsSurviveTranslatedLabels() {
        FxTestUtil.runAndWait(() -> {
            MenuItem german = new MenuItem("Schreibansicht");
            Menu first = new Menu("Ansicht"); first.getItems().add(german);
            MenuBar original = new MenuBar(first); FeatureMenus.assignMissingCommandIds(original);
            var before = new CommandCenter(window, original);
            before.assignShortcut(before.matching("Schreibansicht").getFirst(), "Shortcut+Alt+K");
            MenuItem english = new MenuItem("Writing view");
            Menu translated = new Menu("View"); translated.getItems().add(english);
            MenuBar rebuilt = new MenuBar(translated); FeatureMenus.assignMissingCommandIds(rebuilt);
            new CommandCenter(window, rebuilt);
            assertEquals(german.getId(), english.getId());
            assertEquals(german.getAccelerator(), english.getAccelerator());
        });
    }

    @Test void visibleFavoriteHonorsParentDisableAndTogglesCheckMenuState() {
        FxTestUtil.runAndWait(() -> {
            window.show();
            CheckMenuItem toggle = new CheckMenuItem("Focus paragraph");
            toggle.setId("test.toggle");
            Menu parent = new Menu("Writing"); parent.getItems().add(toggle);
            Menu root = new Menu("View"); root.getItems().add(parent);
            CommandCenter nested = new CommandCenter(window, new MenuBar(root));
            var command = nested.matching("Focus paragraph").getFirst();
            nested.pin(command, true);
            var toolbar = (javafx.scene.layout.HBox) window.getChrome().getChildren().getLast();
            Button button = (Button) toolbar.getChildren().getFirst();
            window.getScene().getRoot().applyCss(); window.getScene().getRoot().layout();
            assertTrue(button.isVisible()); assertFalse(button.isDisabled());
            button.fire(); assertTrue(toggle.isSelected());
            button.fire(); assertFalse(toggle.isSelected());
            parent.setDisable(true); assertTrue(button.isDisabled());
            assertFalse(nested.execute(command)); assertFalse(toggle.isSelected());
            parent.setDisable(false); root.setVisible(false); assertTrue(button.isDisabled());
            root.setVisible(true); assertFalse(button.isDisabled());
            assertTrue(nested.execute(command)); assertTrue(toggle.isSelected());
        });
    }
    @Test void favoriteRadioPreservesToggleGroupAndCommandSearchUsesSameInvocation() {
        FxTestUtil.runAndWait(() -> {
            window.show();
            RadioMenuItem first = new RadioMenuItem("First"); first.setId("radio.first");
            RadioMenuItem second = new RadioMenuItem("Second"); second.setId("radio.second");
            ToggleGroup group = new ToggleGroup(); first.setToggleGroup(group); second.setToggleGroup(group);
            first.setSelected(true);
            Menu menu = new Menu("Radio"); menu.getItems().addAll(first, second);
            CommandCenter radio = new CommandCenter(window, new MenuBar(menu));
            var command = radio.matching("Second").getFirst();
            assertTrue(radio.execute(command)); assertTrue(second.isSelected()); assertFalse(first.isSelected());
            assertTrue(radio.execute(command)); assertTrue(second.isSelected());
            second.setDisable(true); assertFalse(radio.execute(command)); assertTrue(second.isSelected());
            assertThrows(IllegalArgumentException.class, () -> radio.pin(command("Alpha"), true));
        });
    }

    @Test void migratesLegacyFeatureShortcutsAndFavoritesToSemanticIds() {
        FxTestUtil.runAndWait(() -> {
            MenuItem item = new MenuItem("Move paragraph up"); item.setId("edit.moveParagraphUp");
            item.getProperties().put(CommandIdentity.LEGACY_ID, "feature.menu1.item19.item6");
            Menu menu = new Menu("Text"); menu.getItems().add(item);
            I18n.setPreference("shortcut.feature.menu1.item19.item6", "Shortcut+Alt+M");
            I18n.setPreference("toolbar.pinned", "feature.menu1.item19.item6");
            var migrated = new CommandCenter(window, new MenuBar(menu));
            var command = migrated.matching("Move paragraph up").getFirst();
            assertEquals(KeyCombination.keyCombination("Shortcut+Alt+M"), item.getAccelerator());
            assertEquals("Shortcut+Alt+M", I18n.preference("shortcut.edit.moveParagraphUp", ""));
            assertTrue(migrated.isPinned(command));
            assertEquals("edit.moveParagraphUp", I18n.preference("toolbar.pinned", ""));
            migrated.assignShortcut(command, "Shortcut+Alt+M");
            migrated.assignShortcut(command, "");
            new CommandCenter(window, new MenuBar(menu));
            assertNull(item.getAccelerator(), "An explicitly removed semantic shortcut must not be restored from its legacy alias");
        });
    }

    @Test void tabShortcutOwnersMayUseTheirReservedKeys() {
        FxTestUtil.runAndWait(() -> {
            MenuItem tab = new MenuItem("New tab"); tab.setId("tabs.new");
            Menu menu = new Menu("Tabs"); menu.getItems().add(tab);
            var tabs = new CommandCenter(window, new MenuBar(menu));
            var command = tabs.matching("New tab").getFirst();
            tabs.assignShortcut(command, "Shortcut+T");
            tabs.assignShortcut(tabs.matching("New tab").getFirst(), "Shortcut+T");
            assertEquals(KeyCombination.keyCombination("Shortcut+T"), tab.getAccelerator());
        });
    }

    @Test void favoriteIconsAndExplanationTrackShortcutToggleAndAvailability() {
        FxTestUtil.runAndWait(() -> {
            CheckMenuItem item = new CheckMenuItem("Focus paragraph"); item.setId("view.focusParagraph");
            Menu menu = new Menu("Writing view"); menu.getItems().add(item);
            var favoriteCenter = new CommandCenter(window, new MenuBar(menu));
            var command = favoriteCenter.matching("Focus paragraph").getFirst(); favoriteCenter.pin(command, true);
            var bar = (javafx.scene.layout.HBox) window.getChrome().getChildren().getLast();
            Button button = (Button) bar.getChildren().getFirst();
            assertNotNull(button.getGraphic());
            favoriteCenter.assignShortcut(command, "Shortcut+Alt+F");
            assertTrue(button.getTooltip().getText().contains(item.getAccelerator().getDisplayText()));
            String inactive = button.getTooltip().getText();
            button.fire(); assertTrue(item.isSelected());
            assertNotEquals(inactive, button.getTooltip().getText());
            menu.setDisable(true); assertTrue(button.isDisable());
            assertTrue(button.getTooltip().getText().contains(FeatureUi.text("nicht verfügbar", "Unavailable")));
            favoriteCenter.pin(command, false); assertFalse(bar.isVisible());
            favoriteCenter.dispose();
        });
    }

}
