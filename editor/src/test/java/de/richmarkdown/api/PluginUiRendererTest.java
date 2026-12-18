/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.FxTestUtil;
import de.richmarkdown.plugins.*;
import java.util.*;
import javafx.scene.control.*;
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
