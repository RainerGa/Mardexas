/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import de.richmarkdown.editor.MarkdownEditor;
import javafx.event.Event;
import javafx.scene.Scene;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.PickResult;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.junit.jupiter.api.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class EditorPluginContextMenusTest {
    private Stage stage;
    private MarkdownEditor editor;
    private ContextMenu source;
    private EditorPluginContextMenus registration;
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }
    @BeforeEach void setup() throws Exception {
        FxTestUtil.runAndWait(() -> {
            editor = new MarkdownEditor();
            stage = new Stage(); stage.setScene(new Scene(editor.getControl(), 800, 600)); stage.show();
            source = new ContextMenu();
            registration = new EditorPluginContextMenus(editor.getControl(), source, "Plugins");
        });
        GuiTestSupport.pulses();
    }
    @AfterEach void cleanup() {
        FxTestUtil.runAndWait(() -> {
            registration.close();
            for (Window window : List.copyOf(Window.getWindows())) if (window instanceof ContextMenu popup) popup.hide();
            stage.hide();
        });
    }

    @Test void mergesIntoTheActualEditorPopupAndDisposesOnlyPluginContributions() {
        FxTestUtil.runAndWait(() -> {
            var invoked = new AtomicInteger();
            var command = new MenuItem("example.plugin — Example");
            command.setOnAction(event -> invoked.incrementAndGet());
            source.getItems().add(command);
            var point = editor.getControl().localToScreen(20, 20);
            Event.fireEvent(editor.getControl(), new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED,
                    20, 20, point.getX(), point.getY(), false, new PickResult(editor.getControl(), 20, 20)));
            ContextMenu popup = Window.getWindows().stream().filter(ContextMenu.class::isInstance)
                    .map(ContextMenu.class::cast).filter(menu -> menu != source).findFirst().orElseThrow();
            var builtins = popup.getItems().stream().filter(item -> !(item instanceof Menu)
                    || !item.getText().equals("Plugins")).toList();
            assertTrue(builtins.size() > 2, "Actual editor commands must be present");
            Menu plugins = (Menu) popup.getItems().getLast();
            assertEquals("Plugins", plugins.getText());
            plugins.getItems().getFirst().fire();
            assertEquals(1, invoked.get());
            command.setDisable(true);
            assertTrue(plugins.getItems().getFirst().isDisable());
            registration.close();
            assertFalse(popup.getItems().contains(plugins));
            assertTrue(popup.getItems().size() > 1);
        });
    }

    @Test void updatesVisibleMenuAndLeavesOtherControlsUntouched() {
        FxTestUtil.runAndWait(() -> {
            var builtin = new MenuItem("Host action");
            var popup = new ContextMenu(builtin);
            var unrelated = new ContextMenu(new MenuItem("Other"));
            popup.show(editor.getControl(), 30, 30);
            unrelated.show(stage, 100, 100);
            assertEquals(List.of(builtin), popup.getItems());
            source.getItems().add(new MenuItem("Plugin action"));
            assertEquals(3, popup.getItems().size());
            assertEquals(1, unrelated.getItems().size());
            source.getItems().clear();
            assertEquals(List.of(builtin), popup.getItems());
        });
    }
}
