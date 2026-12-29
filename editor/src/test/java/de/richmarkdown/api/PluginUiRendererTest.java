/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.plugins.*;
import java.util.*;
import javafx.scene.control.*;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class PluginUiRendererTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @Test void requiredInputsAreNativeBoundedAndDisposed() {
        FxTestUtil.runAndWait(() -> {
            var events = new ArrayList<String>(); var renderer = new PluginUiRenderer((id, values) -> events.add(id));
            var spec = new UiNode("name", UiNode.Kind.TEXT_FIELD, "Name", "", true, true, true, 0, 100, List.of(), List.of(), List.of(), List.of());
            var input = (TextField)renderer.render(spec); assertFalse(renderer.valid()); input.setText("Name"); assertTrue(renderer.valid());
            assertEquals(Map.of("name", "Name"), renderer.values()); input.setText("x".repeat(16385)); assertEquals("Name", input.getText());
            assertEquals("Name", input.getAccessibleText()); renderer.close(); assertTrue(renderer.values().isEmpty()); assertTrue(events.isEmpty());
        });
    }
    @Test void buttonActionIncludesLatestInputWithoutDelayedDuplicateEvent() throws Exception {
        var events = new ArrayList<String>();
        var renderer = FxTestUtil.callAndWait(() -> {
            var view = new PluginUiRenderer((id, values) -> events.add(id + ":" + values.get("input")));
            var field = (TextField) view.render(UiNode.leaf("input", UiNode.Kind.TEXT_FIELD, "Text", ""));
            var button = (Button) view.render(UiNode.leaf("send", UiNode.Kind.BUTTON, "Send", ""));
            field.setText("Latest text");
            button.fire();
            return view;
        });
        try {
            var elapsed = new java.util.concurrent.CountDownLatch(1);
            FxTestUtil.runAndWait(() -> {
                var pause = new javafx.animation.PauseTransition(javafx.util.Duration.millis(250));
                pause.setOnFinished(_ -> elapsed.countDown());
                pause.play();
            });
            assertTrue(elapsed.await(5, java.util.concurrent.TimeUnit.SECONDS));
            FxTestUtil.runAndWait(() -> assertEquals(List.of("send:Latest text"), events));
        } finally {
            FxTestUtil.runAndWait(renderer::close);
        }
    }

    @Test void conversationComposerUsesNativePrimaryActionAndWraps() {
        FxTestUtil.runAndWait(() -> {
            var events = new ArrayList<String>();
            var renderer = new PluginUiRenderer((id, values) -> events.add(id + ":" + values.get("input")));
            var composer = new UiNode("input", UiNode.Kind.COMPOSER, "Instruction", "", true, true, false,
                    0, 100, List.of("send", "cancel"), List.of(), List.of(), List.of());
            var message = new UiNode("message", UiNode.Kind.CHAT_MESSAGE, "Assistant", "**Bold**", true, true, false,
                    0, 100, List.of("markdown"), List.of(), List.of(), List.of());
            var root = new UiNode("root", UiNode.Kind.VBOX, "Conversation", "", true, true, false, 0, 100,
                    List.of(), List.of(), List.of(), List.of(message, composer,
                    UiNode.leaf("send", UiNode.Kind.PRIMARY_BUTTON, "Send", "")));
            var view = renderer.tool(new UiView("document", "conversation", "Conversation", UiView.Dock.RIGHT, true,
                    root, List.of(), List.of()));
            var area = (TextArea)view.lookup("#plugin-ui-input");
            var button = (Button)view.lookup("#plugin-ui-send");
            assertTrue(area.isWrapText());
            assertTrue(button.isDisabled());
            area.setText("Latest");
            assertFalse(button.isDisabled());
            button.fire();
            assertEquals(List.of("send:Latest"), events);
            assertFalse(view.lookupAll(".plugin-message-bold").isEmpty());
            renderer.close();
        });
    }

    @Test void composerCanRequestCaretAtEndAfterSwitchingViews() {
        FxTestUtil.runAndWait(() -> {
            var renderer = new PluginUiRenderer((_, _) -> { });
            var composer = new UiNode("input", UiNode.Kind.COMPOSER, "Instruction", "Use this template",
                    true, true, false, 0, 100, List.of("send", "cancel", "focus"), List.of(), List.of(), List.of());
            var area = (TextArea) renderer.render(composer);
            var stage = new javafx.stage.Stage();
            stage.setScene(new javafx.scene.Scene(new VBox(new Button("Use"), area)));
            try {
                stage.show();
                renderer.focusComposer();
                assertSame(area, stage.getScene().getFocusOwner());
                assertEquals(area.getLength(), area.getCaretPosition());
            } finally {
                stage.hide();
                renderer.close();
            }
        });
    }

    @Test void historyFollowsNewMessagesUntilTheReaderScrollsUp() {
        FxTestUtil.runAndWait(() -> {
            var renderer = new PluginUiRenderer((_, _) -> {});
            var history = new UiNode("history", UiNode.Kind.SCROLL, "", "", true, true, false,
                    0, 100, List.of(), List.of(), List.of(), List.of(UiNode.leaf("first", UiNode.Kind.LABEL, "First", "")));
            var first = (ScrollPane) renderer.render(history);
            var next = (ScrollPane) renderer.render(new UiNode("history", UiNode.Kind.SCROLL, "", "end",
                    true, true, false, 0, 100, List.of(), List.of(), List.of(), history.children()));
            first.setViewportBounds(new javafx.geometry.BoundingBox(0, 0, 300, 180));
            ((Region) first.getContent()).resize(300, 100);
            PluginUiRenderer.ViewState.capture(first).restore(next);
            assertEquals(1, next.getVvalue());
            ((Region) first.getContent()).resize(300, 500);
            first.setVvalue(.25);
            PluginUiRenderer.ViewState.capture(first).restore(next);
            assertEquals(.25, next.getVvalue());
            renderer.close();
        });
    }

    @Test void splitKeepsItsLowerQuarterAndNativeIconWhenResized() {
        FxTestUtil.runAndWait(() -> {
            var renderer = new PluginUiRenderer((_, _) -> {});
            var icon = new UiNode("icon", UiNode.Kind.ICON_BUTTON, "Kürzen", "", true, true, false,
                    0, 100, List.of("menu.outdent"), List.of(), List.of(), List.of());
            var root = new UiNode("split", UiNode.Kind.VERTICAL_SPLIT, "", "", true, true, false,
                    25, 100, List.of(), List.of(), List.of(), List.of(icon,
                    UiNode.leaf("lower", UiNode.Kind.TEXT_AREA, "", "Text")));
            var split = (VBox) renderer.render(root);
            assertNotNull(((Button) split.lookup("#plugin-ui-icon")).getGraphic());
            for (int height : List.of(600, 960)) {
                split.resize(360, height);
                split.layout();
                assertEquals(height / 4.0, split.getChildren().getLast().getLayoutBounds().getHeight(), 1);
            }
            renderer.close();
        });
    }

    @Test void actionCardsReflowAndRetainNativeButtonActions() {
        FxTestUtil.runAndWait(() -> {
            var events = new ArrayList<String>();
            var renderer = new PluginUiRenderer((id, values) -> events.add(id));
            var cards = List.of(
                    new UiNode("improve", UiNode.Kind.ACTION_CARD, "Text verbessern", "Klarer, präziser und stilistisch stimmig.",
                            true, true, false, 0, 100, List.of("menu.writingAssist", "send"), List.of(), List.of(), List.of()),
                    UiNode.leaf("structure", UiNode.Kind.ACTION_CARD, "Dokumentstruktur prüfen", "Gliederung, Logik und Leserführung analysieren."),
                    UiNode.leaf("shorten", UiNode.Kind.ACTION_CARD, "Kürzer formulieren", "Auf das Wesentliche konzentrieren."));
            var grid = (javafx.scene.layout.GridPane) renderer.render(new UiNode("cards", UiNode.Kind.CARD_GRID, "", "",
                    true, true, false, 0, 100, List.of(), List.of(), List.of(), cards));
            var composer = (TextArea) renderer.render(new UiNode("input", UiNode.Kind.COMPOSER, "Instruction", "",
                    true, true, false, 0, 100, List.of("send"), List.of(), List.of(), List.of()));
            var root = new VBox(8, renderer.render(UiNode.leaf("welcome", UiNode.Kind.HEADING, "Wie kann ich Ihnen helfen?",
                    "Wählen Sie eine Schnellaktion.")), grid, composer);
            var scene = new javafx.scene.Scene(root, 320, 500);
            scene.getStylesheets().add(Objects.requireNonNull(getClass().getResource("/de/richmarkdown/ui/app.css")).toExternalForm());
            var stage = new javafx.stage.Stage();
            stage.setScene(scene);
            try {
                stage.show();
                root.applyCss();
                root.layout();
                var first = (Button) grid.getChildren().get(0);
                var second = (Button) grid.getChildren().get(1);
                assertEquals(1, grid.getColumnConstraints().size());
                assertTrue(second.getLayoutY() > first.getLayoutY());
                // GridPane rounds the track and the button separately on scaled displays.
                assertTrue(first.getWidth() <= grid.getWidth() + 1);
                assertTrue(first.getAccessibleText().contains("Klarer"));
                assertTrue(first.isFocusTraversable());
                first.fire();
                assertEquals(List.of("improve"), events);
                assertSame(composer, scene.getFocusOwner());
                var state = PluginUiRenderer.ViewState.capture(root);
                composer.setText("Editable prompt");
                state.restore(root);
                assertEquals(composer.getLength(), composer.getCaretPosition());
                grid.resize(740, 400);
                grid.layout();
                assertEquals(3, grid.getColumnConstraints().size());
                assertEquals(first.getLayoutY(), second.getLayoutY(), .5);
                assertTrue(second.getLayoutX() > first.getLayoutX());
            } finally {
                stage.close();
                renderer.close();
            }
        });
    }

    @Test void dateSelectionSendsIsoValuesOnlyWhileTheViewIsActive() {
        FxTestUtil.runAndWait(() -> {
            var events = new ArrayList<String>();
            var renderer = new PluginUiRenderer((id, values) -> events.add(values.get(id)));
            var spec = new UiNode("due", UiNode.Kind.DATE_PICKER, "Date", "", true, true, true,
                    0, 0, List.of(), List.of(), List.of(), List.of());
            var picker = (DatePicker)renderer.render(spec);
            assertFalse(picker.isEditable());
            assertFalse(renderer.valid());
            picker.setValue(java.time.LocalDate.of(2028, 2, 29));
            assertTrue(renderer.valid());
            assertEquals(List.of("2028-02-29"), events);
            picker.setValue(null);
            assertFalse(renderer.valid());
            renderer.close();
            picker.setValue(java.time.LocalDate.of(2028, 3, 1));
            assertEquals(1, events.size());
        });
    }

    @Test void nativeTableFilteringKeepsStableRowIdsAndSortFlags() {
        FxTestUtil.runAndWait(() -> {
            var renderer = new PluginUiRenderer((id, values) -> { });
            var spec = new UiNode("table", UiNode.Kind.TABLE_VIEW, "Results", "", true, true, false, 0, 100, List.of(),
                    List.of(new UiNode.Column("name", "Name", true)), List.of(new UiNode.Row("one", Map.of("name", "Alpha")), new UiNode.Row("two", Map.of("name", "Beta"))), List.of());
            var root = (VBox)renderer.render(spec); var filter = (TextField)root.getChildren().getFirst(); var table = (TableView<?>)root.getChildren().getLast();
            assertEquals(2, table.getItems().size()); filter.setText("beta"); assertEquals(1, table.getItems().size()); assertEquals("two", ((UiNode.Row)table.getItems().getFirst()).id());
            assertTrue(table.getColumns().getFirst().isSortable()); renderer.close();
        });
    }
}
