package de.richmarkdown.ui;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.GuiTestSupport;
import javafx.scene.paint.Color;
import javafx.scene.text.Text;
import de.richmarkdown.i18n.I18n;
import de.richmarkdown.settings.ApplicationSettings;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AccessibilityOptionsTest {
    @BeforeAll static void toolkit() throws Exception { FxTestUtil.startToolkit(); }

    @Test void paperAndTextFollowReadabilitySettings() throws Exception {
        EditorWindow window = FxTestUtil.callAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            return new EditorWindow();
        });
        try {
            FxTestUtil.runAndWait(() -> {
                window.setWidth(1000);
                window.setHeight(720);
                window.show();
                window.getEditor().setMarkdown("");
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var access = new AccessibilityOptions(window);
                var area = window.getEditorControl();
                for (boolean contrast : new boolean[]{false, true}) {
                    access.apply(true, contrast, 17);
                    area.applyCss();
                    area.layout();
                    var image = area.snapshot(null, null);
                    var bar = area.lookup(".scroll-bar:horizontal");
                    double bottom = bar.isVisible()
                            ? area.sceneToLocal(bar.localToScene(bar.getBoundsInLocal())).getMinY()
                            : image.getHeight();
                    int x = (int) image.getWidth() / 2;
                    for (int y = 5; y < bottom - 2; y++) {
                        assertEquals(Color.BLACK, image.getPixelReader().getColor(x, y), "row " + y);
                    }
                }
                window.getEditor().setMarkdown("Probe");
            });
            GuiTestSupport.pulses();
            FxTestUtil.runAndWait(() -> {
                var access = new AccessibilityOptions(window);
                var area = window.getEditorControl();
                for (boolean dark : new boolean[]{true, false}) {
                    access.apply(dark, false, 13);
                    area.applyCss();
                    var text = area.lookupAll(".text-flow > Text").stream()
                            .map(Text.class::cast).filter(node -> "Probe".equals(node.getText()))
                            .findFirst().orElseThrow();
                    assertEquals(dark ? Color.WHITE : Color.BLACK, text.getFill());
                }
            });
        } finally {
            FxTestUtil.runAndWait(() -> {
                window.disposeFeatures();
                window.close();
                I18n.resetSettingsStore();
            });
        }
    }
    @Test void displayOptionsDoNotModifyMarkdownOrDirtyState() {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(ApplicationSettings.inMemory());
            EditorWindow window = new EditorWindow();
            try {
                window.getScene().getRoot().applyCss();
                var access = new AccessibilityOptions(window);
                String markdown = window.getEditor().getMarkdownSource();
                boolean dirty = window.getEditor().isModified();
                access.apply(true, false, 17); assertTrue(window.getEditorRoot().getStyle().contains("17px"));
                access.apply(false, true, 20); assertTrue(window.getEditorRoot().getStyle().contains("yellow"));
                access.apply(false, false, 13); assertFalse(window.getEditorRoot().getStyle().contains("black"));
                assertEquals(markdown, window.getEditor().getMarkdownSource()); assertEquals(dirty, window.getEditor().isModified());
                assertThrows(IllegalArgumentException.class, () -> access.apply(false,false,99));
            } finally { window.disposeFeatures(); window.close(); I18n.resetSettingsStore(); }
        });
    }

    @Test void confirmedAccessibilitySettingsPersistAndCancellationLeavesThemIntact(
            @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) {
        FxTestUtil.runAndWait(() -> {
            I18n.setSettingsStore(new ApplicationSettings(directory));
            var window = new EditorWindow();
            try {
                window.show();
                var access = new AccessibilityOptions(window);
                for (boolean accept : new boolean[]{true, false}) {
                    javafx.application.Platform.runLater(() -> {
                        for (var stage : java.util.List.copyOf(javafx.stage.Window.getWindows())) {
                            if (stage.getScene().getRoot() instanceof javafx.scene.control.DialogPane pane) {
                                var controls = ((javafx.scene.layout.VBox) pane.getContent()).getChildren();
                                ((javafx.scene.control.CheckBox) controls.get(0)).setSelected(accept);
                                ((javafx.scene.control.CheckBox) controls.get(1)).setSelected(accept);
                                var size = (javafx.scene.control.Spinner<?>) controls.get(3);
                                size.getEditor().setText(accept ? "22" : "15");
                                var type = accept ? javafx.scene.control.ButtonType.OK : javafx.scene.control.ButtonType.CANCEL;
                                ((javafx.scene.control.Button) pane.lookupButton(type)).fire();
                            }
                        }
                    });
                    access.show();
                    assertEquals("22", I18n.preference("access.size", ""));
                    assertEquals("true", I18n.preference("access.dark", ""));
                    assertEquals("true", I18n.preference("access.contrast", ""));
                    assertTrue(window.getEditorRoot().getStyle().contains("22px"));
                }
            } finally {
                window.disposeFeatures();
                window.close();
                I18n.resetSettingsStore();
            }
        });
    }
}
