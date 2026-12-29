/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.io.WorkspaceSession;
import de.richmarkdown.plugins.UiNode;
import de.richmarkdown.settings.ApplicationSettings;
import de.richmarkdown.ui.AccessibilityOptions;
import de.richmarkdown.ui.CommandIcons;
import de.richmarkdown.ui.WorkspaceWindow;
import java.nio.file.Path;
import java.util.List;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextField;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.SVGPath;
import javafx.stage.Stage;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class EditorPluginSidebarTest {
    @TempDir Path profile;

    @BeforeAll static void toolkit() throws Exception {
        FxTestUtil.startToolkit();
    }

    @Test void workspacePluginControlsInheritLiveInterfaceSizeAcrossDocuments() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            var workspace = new WorkspaceWindow(new WorkspaceSession(profile.resolve("session.properties")));
            var root = (BorderPane) workspace.getScene().getRoot();
            try (var first = new EditorPluginSidebar(root, new VBox(), true);
                    var second = new EditorPluginSidebar(root, new VBox(), true);
                    var renderer = new PluginUiRenderer((id, values) -> {})) {
                var document = workspace.newDocument();
                var other = workspace.newDocument();
                workspace.focusDocument(document);
                var access = new AccessibilityOptions(document);
                var field = (TextField) renderer.render(UiNode.leaf("input", UiNode.Kind.TEXT_FIELD, "Text", ""));
                first.content("tools", "Tools").getChildren().add(field);
                first.refresh();
                first.mount(true);
                workspace.show();
                root.applyCss();
                assertEquals(13, field.getFont().getSize(), 0.01);
                access.apply(false, false, 21);
                root.applyCss();
                assertEquals(21, field.getFont().getSize(), 0.01);
                first.mount(false);
                workspace.focusDocument(other);
                var label = (Label) renderer.render(UiNode.leaf("label", UiNode.Kind.LABEL, "Result", ""));
                second.content("tools", "Tools").getChildren().add(label);
                second.refresh();
                second.mount(true);
                root.applyCss();
                assertEquals(21, label.getFont().getSize(), 0.01);
                var tabLabel = (Label) root.lookup("#plugin-sidebar-tabs .tab-label");
                assertEquals(21, tabLabel.getFont().getSize(), 0.01);
            } finally {
                workspace.dispose();
                workspace.close();
                I18n.resetSettingsStore();
            }
        });
    }

    @Test void dragAndKeyboardResizeSurviveProfileReloadAndNarrowWindows() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(new ApplicationSettings(profile));
            try {
                var root = new BorderPane(new Region());
                var left = new Region();
                left.setPrefWidth(200);
                root.setLeft(left);
                var panel = new VBox();
                var stage = new Stage();
                stage.setScene(new Scene(root, 1400, 650));
                try {
                    var secondRoot = new BorderPane();
                    secondRoot.resize(1200, 650);
                    var secondPanel = new VBox();
                    try (var sidebar = new EditorPluginSidebar(root, panel);
                            var second = new EditorPluginSidebar(secondRoot, secondPanel)) {
                        second.content("example.first", "First").getChildren().add(new Label("Other document"));
                        second.refresh();
                        sidebar.content("example.first", "First").getChildren().add(new Label("Content"));
                        sidebar.refresh();
                        stage.show();
                        root.applyCss();
                        root.resize(1400, 650);
                        root.layout();
                        assertEquals(360, panel.getWidth(), 1);
                        var divider = root.lookup("#plugin-sidebar-divider");
                        assertNotNull(divider);
                        mouse(divider, MouseEvent.MOUSE_PRESSED, 1000, true);
                        mouse(divider, MouseEvent.MOUSE_DRAGGED, 760, true);
                        mouse(divider, MouseEvent.MOUSE_RELEASED, 760, false);
                        root.layout();
                        assertEquals(600, panel.getWidth(), 1);
                        Event.fireEvent(divider, new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.LEFT,
                                false, false, false, false));
                        root.layout();
                        // JavaFX snaps the dock and its children separately at fractional scales.
                        assertEquals(632, panel.getWidth(), 2);
                        assertEquals(632, secondPanel.getPrefWidth(), 2);
                        root.resize(800, 650);
                        root.layout();
                        assertEquals(312, panel.getWidth(), 1);
                        assertTrue(root.getCenter().getLayoutBounds().getWidth() >= 280 - 2);
                        root.resize(1400, 650);
                        root.layout();
                        assertEquals(632, panel.getWidth(), 2);
                    }
                } finally {
                    stage.hide();
                }
                // A fresh settings store and sidebar model the next application start.
                I18n.setSettingsStore(new ApplicationSettings(profile));
                var reopened = new BorderPane(new Region());
                reopened.resize(1400, 650);
                var restored = new VBox();
                try (var sidebar = new EditorPluginSidebar(reopened, restored)) {
                    sidebar.content("example.first", "First").getChildren().add(new Label("Restored document"));
                    sidebar.refresh();
                    assertEquals(632, restored.getPrefWidth(), 2);
                }
            } finally {
                I18n.resetSettingsStore();
            }
        });
    }

    @Test void workspaceIconsResolveColorsWithOnlyThePanelStylesheet() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            var root = new BorderPane();
            var panel = new VBox();
            panel.getStylesheets().add(CommandIcons.class.getResource("app.css").toExternalForm());
            var stage = new Stage();
            stage.setScene(new Scene(root, 900, 600));
            try (var sidebar = new EditorPluginSidebar(root, panel, true)) {
                var icon = CommandIcons.create("menu.new", 18);
                var button = new javafx.scene.control.ToggleButton("", icon);
                button.getStyleClass().add("rme-toolbar-button");
                sidebar.content("tools", "Tools").getChildren().add(button);
                sidebar.refresh();
                sidebar.mount(true);
                stage.show();
                root.applyCss();
                var divider = (javafx.scene.layout.Region) root.lookup("#plugin-sidebar-divider");
                var line = divider.getBackground().getFills().getLast();
                assertEquals(Color.web("#747b85"), line.getFill());
                assertEquals(2, divider.getPrefWidth() - line.getInsets().getLeft() - line.getInsets().getRight());
                var path = (SVGPath) icon.lookup(".rme-command-icon-outline");
                assertNotNull(path);
                assertEquals(Color.web("#202020"), path.getStroke());
                panel.getStyleClass().add("rme-dark");
                root.applyCss();
                assertEquals(Color.web("#eeeeee"), path.getStroke());
                button.setSelected(true);
                root.applyCss();
                assertEquals(Color.WHITE, path.getStroke());
                button.setSelected(false);
                panel.getStyleClass().remove("rme-dark");
                sidebar.mount(false);
                sidebar.mount(true);
                root.applyCss();
                assertEquals(Color.web("#202020"), path.getStroke());
            } finally {
                stage.hide();
            }
            assertFalse(panel.getStyleClass().contains("rme-workspace-sidebar"));
        });
    }

    @Test void workspaceDockUsesFullHeightAndRetainsDocumentSpecificControls() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            var root = new BorderPane(new TabPane(new Tab("Document", new BorderPane(new Region()))));
            var stage = new Stage();
            stage.setScene(new Scene(root, 1250, 780));
            var firstPanel = new VBox();
            var secondPanel = new VBox();
            try (var first = new EditorPluginSidebar(root, firstPanel, true)) {
                var titles = java.util.Map.of("one", "First", "two", "Second");
                var draft = new TextField("First document");
                first.content("two", "Second").getChildren().add(draft);
                first.available(titles);
                first.mount(true);
                first.select("two");
                stage.show();
                root.applyCss();
                root.layout();
                assertEquals(root.getHeight(), firstPanel.getHeight(), 1);
                assertEquals(0, firstPanel.localToScene(0, 0).getY(), 1);
                try (var second = new EditorPluginSidebar(root, secondPanel, true)) {
                    first.mount(false);
                    second.available(titles);
                    second.mount(true);
                    second.select(first.selection());
                    second.content("two", "Second").getChildren().add(new TextField("Second document"));
                    root.applyCss();
                    root.layout();
                    assertEquals(root.getHeight(), secondPanel.getHeight(), 1);
                    assertEquals("two", second.selection());
                    assertNull(draft.getScene());
                    second.mount(false);
                }
                first.mount(true);
                assertSame(stage.getScene(), draft.getScene());
                assertEquals("First document", draft.getText());
            } finally {
                stage.hide();
            }
            assertNull(root.getRight());
        });
    }

    @Test void oneTabPerPluginKeepsSelectionAndExistingControls() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            try {
                var root = new BorderPane();
                var existing = new Label("Host right content");
                root.setRight(existing);
                var panel = new VBox();
                try (var sidebar = new EditorPluginSidebar(root, panel)) {
                    var first = sidebar.content("example.first", "First");
                    var input = new TextField("Draft");
                    first.getChildren().add(input);
                    var second = sidebar.content("example.second", "Second");
                    second.getChildren().add(new Label("Other content"));
                    sidebar.refresh();
                    var tabs = (TabPane) panel.getChildren().getFirst();
                    assertEquals(List.of("First", "Second"), tabs.getTabs().stream().map(Tab::getText).toList());
                    assertSame(first, sidebar.content("example.first", "Additional view"));
                    first.getChildren().add(new Label("Additional view"));
                    tabs.getSelectionModel().select(1);
                    sidebar.refresh();
                    assertEquals("Second", tabs.getSelectionModel().getSelectedItem().getText());
                    tabs.getSelectionModel().select(0);
                    assertSame(input, first.getChildren().getFirst());
                    assertEquals("Draft", input.getText());
                    first.getChildren().clear();
                    sidebar.refresh();
                    assertEquals(List.of("Second"), tabs.getTabs().stream().map(Tab::getText).toList());
                    second.getChildren().clear();
                    sidebar.refresh();
                    assertTrue(panel.getChildren().isEmpty());
                }
                assertSame(existing, root.getRight());
            } finally {
                I18n.resetSettingsStore();
            }
        });
    }

    private static void mouse(javafx.scene.Node divider, EventType<MouseEvent> type, double screenX, boolean down) {
        Event.fireEvent(divider, new MouseEvent(type, 4, 50, screenX, 100, MouseButton.PRIMARY, 1,
                false, false, false, false, down, false, false, false, false, true, null));
    }
}
