/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginV2ToolsContractTest {
    private static final UiNode ROOT = UiNode.leaf("label", UiNode.Kind.LABEL, "Text", "");
    private static final PluginModelExport.Page PAGE = new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72);
    private static final DocumentModelV2.Layout LAYOUT = new DocumentModelV2.Layout(PAGE, List.of());
    private static final PluginModelExport.Text STYLE = new PluginModelExport.Text(
            "black", "transparent", "Serif", 14, "REGULAR", "NORMAL", false, false, null, null);

    @Test void commandAndStatusContributionsRequireUniqueIdsAndHostIcons() {
        var command = radio("group", "check", "Shortcut+Shift+X");
        var status = new StatusBarContribution("slot", "Text", "check", "tooltip", "cmd");
        var commands = new ArrayList<>(List.of(command));
        var view = new UiView("doc", "view", "Title", UiView.Dock.RIGHT, true, ROOT, commands, List.of(status));
        commands.clear();
        assertEquals(List.of(command), view.commands());
        assertEquals(command.id(), view.status().getFirst().actionId());
        assertThrows(IllegalArgumentException.class, () -> radio("", "check", ""));
        assertThrows(IllegalArgumentException.class, () -> radio("group", "custom", ""));
        assertThrows(IllegalArgumentException.class, () -> radio("group", "", "Alt+F12"));
        assertThrows(IllegalArgumentException.class, () -> new UiCommand.State(true, true, false, " ", ""));
        assertThrows(IllegalArgumentException.class, () -> new StatusBarContribution("slot", "Text", "custom", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new StatusBarContribution("slot", "Text", "", "", "bad id"));
        assertThrows(IllegalArgumentException.class, () -> new UiView("doc", "view", "Title", UiView.Dock.RIGHT,
                true, ROOT, List.of(command, command), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new UiView("doc", "view", "Title", UiView.Dock.RIGHT,
                true, ROOT, List.of(), List.of(status, status)));
    }

    private static UiCommand radio(String group, String icon, String shortcut) {
        return new UiCommand("cmd", UiCommand.Kind.RADIO, group, icon, shortcut, UiCommand.MenuAnchor.PLUGINS,
                Set.of(PluginContributions.Location.MENU), new UiCommand.State(true, true, false, "Label", "Description"));
    }

    @Test void dialogsAndRowActionsKeepBoundedValuesAndStableRowIdentity() {
        for (int timeout : List.of(1000, 180000)) {
            assertEquals(timeout, new DialogSpec("doc", "dialog", "Title", ROOT, "OK", "Cancel", timeout).timeoutMillis());
        }
        for (int timeout : List.of(999, 180001)) {
            assertThrows(IllegalArgumentException.class, () -> new DialogSpec("doc", "dialog", "Title", ROOT, "OK", "Cancel", timeout));
        }
        assertThrows(IllegalArgumentException.class, () -> new DialogSpec("doc", "dialog", "Title", ROOT, "", "Cancel", 1000));
        assertThrows(IllegalArgumentException.class, () -> new DialogSpec("doc", "dialog", "Title", ROOT, "OK", " ", 1000));
        var values = new HashMap<>(Map.of("row", "stable-id"));
        var event = new UiEvent("doc", "view", "table", "select", values);
        var result = new DialogResult(true, values);
        values.clear();
        assertEquals("stable-id", event.values().get("row"));
        assertEquals(event.values(), result.values());
        assertThrows(IllegalArgumentException.class, () -> new UiEvent("doc", "view", "table", "bad action", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new DialogResult(false, Map.of("name", "x".repeat(16385))));
    }

    @Test void hookRegistrationsBoundRulesTimeoutAndCursorPosition() {
        var pattern = new EditorHooks.Pattern("todo ", false, true);
        var rule = new EditorHooks.InputRule("todo", pattern, new EditorHooks.Action("- [ ] ", null, null, null));
        var rules = new ArrayList<>(List.of(rule));
        var registration = hooks(rules, 10);
        rules.clear();
        assertEquals("- [ ] ", registration.rules().getFirst().action().replacePrefix());
        assertEquals(Set.of(EditorHooks.Key.TAB), registration.keys());
        assertEquals(2000, hooks(List.of(rule), 2000).timeoutMillis());
        assertThrows(IllegalArgumentException.class, () -> hooks(List.of(rule, rule), 100));
        assertThrows(IllegalArgumentException.class, () -> hooks(List.of(rule), 9));
        assertThrows(IllegalArgumentException.class, () -> hooks(List.of(rule), 2001));
        assertThrows(IllegalArgumentException.class, () -> new EditorHooks.Pattern("", false, true));
        assertThrows(IllegalArgumentException.class, () -> new EditorHooks.Request("doc", 1, "key", "TAB", -1, "text"));
        assertEquals(new EditorHooks.Result(false, true, "", ""), EditorHooks.Result.declined());
    }

    private static EditorHooks.Registration hooks(List<EditorHooks.InputRule> rules, int timeout) {
        return new EditorHooks.Registration("doc", rules, List.of(), Set.of(EditorHooks.Key.TAB), false,
                Set.of(EditorHooks.Lifecycle.WILL_SAVE), timeout, EditorHooks.TimeoutPolicy.ALLOW);
    }

    @Test void transientOverlaysAndFoldsRejectInvalidCoordinatesAndRenderingValues() {
        var range = overlay(1, 2, 1024, "#FF000080", 0.5);
        var layer = new EditorOverlays("doc", 1, "layer", true, List.of(range));
        assertEquals("#FF000080", layer.ranges().getFirst().foreground());
        for (double opacity : List.of(-0.1, 1.1, Double.NaN, Double.POSITIVE_INFINITY)) {
            assertThrows(IllegalArgumentException.class, () -> overlay(1, 2, 0, "", opacity));
        }
        assertThrows(IllegalArgumentException.class, () -> overlay(1, 1, 0, "", 1));
        assertThrows(IllegalArgumentException.class, () -> overlay(-1, 1, 0, "", 1));
        assertThrows(IllegalArgumentException.class, () -> overlay(1, 2, -1025, "", 1));
        assertThrows(IllegalArgumentException.class, () -> overlay(1, 2, 1025, "", 1));
        assertThrows(IllegalArgumentException.class, () -> overlay(1, 2, 0, "red", 1));
        assertThrows(IllegalArgumentException.class, () -> new EditorOverlays("doc", -1, "layer", true, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new EditorOverlays("doc", 1, "layer", true, Collections.nCopies(1025, range)));
        var fold = new EditorFoldRanges.Range(1, 3);
        assertEquals(List.of(fold), new EditorFoldRanges("doc", 1, List.of(fold)).ranges());
        assertThrows(IllegalArgumentException.class, () -> new EditorFoldRanges.Range(1, 1));
        assertThrows(IllegalArgumentException.class, () -> new EditorFoldRanges("doc", -1, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new EditorFoldRanges("doc", 1, Collections.nCopies(257, fold)));
    }

    private static EditorOverlays.Range overlay(int start, int end, int priority, String color, double opacity) {
        return new EditorOverlays.Range(start, end, priority, color, "", EditorOverlays.UnderlineStyle.WAVE, true, opacity, "tip");
    }

    @Test void typedDocumentEventsValidateDeltaAndSelectionRevisions() {
        var delta = new DocumentEventV2.TextDelta(1, 2, 3);
        var changes = new ArrayList<>(List.of(delta));
        var event = new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CHANGED, changes, 4, 0, 4, 1);
        changes.clear();
        assertEquals(List.of(delta), event.deltas());
        assertEquals(1, event.baseRevision());
        assertEquals(-1, new DocumentEventV2("doc", 2, DocumentEventV2.Kind.SAVED, List.of(), 0, 0, 0).baseRevision());
        assertThrows(IllegalArgumentException.class, () -> new DocumentEventV2.TextDelta(1, 2, -1));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CHANGED, List.of(), 0, 0, 0, 3));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CHANGED, List.of(), 0, 4, 1));
        assertThrows(IllegalArgumentException.class, () -> new DocumentEventV2("doc", 2, DocumentEventV2.Kind.CHANGED, Collections.nCopies(257, delta), 0, 0, 0));
        assertTrue(new WidgetActionEvent("doc", 2, "widget", true).selected());
        assertThrows(IllegalArgumentException.class, () -> new WidgetActionEvent("doc", -1, "widget", false));
    }

    @Test void completeModelPreservesFieldsAnnotationsAndTableWidthsAcrossJson() {
        var table = new PluginModelExport.Table(1, 2, List.of(List.of("LEFT", "RIGHT")));
        var paragraph = new PluginModelExport.Paragraph(1, "LEFT", 0, 0, 0, 0, 0, "NONE", 1, false, false, table);
        var run = new PluginModelExport.Run(0, 2, STYLE, null, paragraph);
        var field = pluginField("{}");
        var annotation = new DocumentModelV2.Annotation("note", 0, 2, "COMMENT", "Grüße", Map.of("tag", "value"));
        var widths = new DocumentModelV2.TableWidths(0, List.of(100.0, 200.0));
        var model = new DocumentModelV2.Model("😀", List.of(run), 2, LAYOUT, List.of(field), Map.of("title", "Test"),
                List.of(annotation), List.of(widths));
        var snapshot = new DocumentModelV2.Snapshot("doc", 4, model);
        var gson = new com.google.gson.Gson();
        assertEquals(snapshot, gson.fromJson(gson.toJson(snapshot), DocumentModelV2.Snapshot.class));
        assertEquals(field, new DocumentModelV2.RefreshRequest("doc", field).field());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("😀", List.of(run), 2, LAYOUT,
                List.of(), Map.of(), List.of(), List.of(new DocumentModelV2.TableWidths(0, List.of(100.0)))));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("😀", List.of(run), 2, LAYOUT,
                List.of(), Map.of(), List.of(), List.of(widths, widths)));
    }

    private static DocumentModelV2.Field pluginField(String config) {
        return new DocumentModelV2.Field(0, "PLUGIN_FIELD", "name", "", "", "value", "test.plugin", "type", config);
    }

    @Test void liveModelRejectsDuplicateAndOutOfBoundsReferences() {
        var field = pluginField("{}");
        var note = new DocumentModelV2.Annotation("note", 0, 1, "REVIEW", "", Map.of());
        var run = new PluginModelExport.Run(0, 1, STYLE, null, null);
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("a", List.of(run), 0, LAYOUT,
                List.of(field, field), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("a", List.of(run), 0, LAYOUT,
                List.of(), Map.of(), List.of(note, note), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("a", List.of(run), 0, LAYOUT,
                List.of(), Map.of(), List.of(new DocumentModelV2.Annotation("note", 0, 2, "TAG", "", Map.of())), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("a", List.of(run), 0, LAYOUT,
                List.of(), Map.of(), List.of(), List.of(new DocumentModelV2.TableWidths(0, List.of()))));
        var image = new PluginModelExport.Run(0, 1, null, new PluginModelExport.Image("a", -1, -1, null), null);
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("a", List.of(image), 0, LAYOUT,
                List.of(field), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("b", List.of(image), 0, LAYOUT,
                List.of(), Map.of(), List.of(), List.of()));
    }

    @Test void modelEditsEnforceRevisionFieldConfigurationAndLayoutLimits() {
        var query = new DocumentModelV2.Query("doc", 3);
        var model = new DocumentModelV2.Model("", List.of(), 0, LAYOUT, List.of(), Map.of(), List.of(), List.of());
        var mode = DocumentModelV2.ImportMode.REPLACE_RANGE;
        assertEquals(model, new DocumentModelV2.Transaction("doc", 3, mode, 0, 1, model).model());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Transaction("doc", 3, mode, 2, 1, model));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Query("doc", -1));
        assertEquals(LAYOUT, new DocumentModelV2.LayoutEdit(query, LAYOUT).layout());
        assertEquals(Map.of("title", "A"), new DocumentModelV2.MetadataEdit(query, Map.of("title", "A")).properties());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.MetadataEdit(query, Map.of("bad key", "A")));
        var note = new DocumentModelV2.Annotation("note", 0, 0, "TAG", "", Map.of());
        assertEquals(List.of(note), new DocumentModelV2.AnnotationsEdit(query, List.of(note)).annotations());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.AnnotationsEdit(query, Collections.nCopies(1025, note)));
        assertNull(new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.REMOVE, 0, 1, null).field());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.UPDATE, 0, 1, null));
        assertThrows(IllegalArgumentException.class, () -> pluginField("[]"));
        assertThrows(IllegalArgumentException.class, () -> pluginField("{"));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Field(-1, "DATE", "", "", "", "", "", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Field(0, "DATE", "", "", "", "", "", "", "{}"));
        assertEquals("yyyy", new DocumentModelV2.Field(0, "DATE", "", "yyyy", "de", "", "", "", "").pattern());
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Annotation("note", 0, 0, "UNKNOWN", "", Map.of()));
        for (double width : List.of(0.0, 10001.0, Double.NaN)) {
            assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.TableWidths(0, List.of(width)));
        }
        var invalid = new PluginModelExport.HeaderFooter("HEADER", "ALL_PAGES", "Header", -1, 0);
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Layout(PAGE, List.of(invalid)));
    }

    @Test void imageUploadChunksRespectTotalLengthAndCommitOnlyAtTheEnd() {
        var first = chunk(0, "AQ==", false);
        var last = chunk(1, "Ag==", true);
        assertEquals(first.uploadId(), last.uploadId());
        assertEquals(first.sha256(), last.sha256());
        assertTrue(last.commit());
        assertThrows(IllegalArgumentException.class, () -> chunk(0, "AQ==", true));
        assertThrows(IllegalArgumentException.class, () -> chunk(2, "AQ==", false));
        assertThrows(IllegalArgumentException.class, () -> chunk(3, "", false));
        assertThrows(IllegalArgumentException.class, () -> chunk(-1, "", false));
        assertThrows(IllegalArgumentException.class, () -> chunk(0, "AQ", false));
        assertThrows(IllegalArgumentException.class, () -> new DocumentImageStreamEdit("doc", 1, "upload", 0, 0,
                "image/svg+xml", 2, "0".repeat(64), 0, "AQI=", true));
    }

    private static DocumentImageStreamEdit chunk(int offset, String data, boolean commit) {
        return new DocumentImageStreamEdit("doc", 1, "upload", 0, 0, "image/png", 2, "0".repeat(64), offset, data, commit);
    }

    @Test void splitAndScrollPanelsRequireValidChildrenAndHeightLimits() {
        var bottom = UiNode.leaf("bottom", UiNode.Kind.LABEL, "Text", "");
        var children = List.of(ROOT, bottom);
        var split = new UiNode("split", UiNode.Kind.VERTICAL_SPLIT, "", "", true, true, false,
                40, 100, List.of(), List.of(), List.of(), children);
        assertEquals(children, split.children());
        assertThrows(IllegalArgumentException.class, () -> new UiNode("split", UiNode.Kind.VERTICAL_SPLIT, "", "", true,
                true, false, 40, 100, List.of(), List.of(), List.of(), List.of(ROOT)));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("split", UiNode.Kind.VERTICAL_SPLIT, "", "", true,
                true, false, 100, 100, List.of(), List.of(), List.of(), children));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("scroll", UiNode.Kind.SCROLL, "", "", true,
                true, false, 0, 100, List.of("limit"), List.of(), List.of(), List.of(ROOT)));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("scroll", UiNode.Kind.SCROLL, "", "", true,
                true, false, 40, 100, List.of("limit"), List.of(), List.of(), children));
        assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("icon", UiNode.Kind.ICON_BUTTON, "", ""));
        assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("check", UiNode.Kind.CHECK_BOX, "", "yes"));
        assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("spin", UiNode.Kind.SPIN_INTEGER, "", "101"));
        assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("progress", UiNode.Kind.PROGRESS, "", "NaN"));
        assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("combo", UiNode.Kind.COMBO_BOX, "", "missing"));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("table", UiNode.Kind.TABLE_VIEW, "", "", true,
                true, false, 0, 100, List.of(), List.of(), List.of(new UiNode.Row("row", Map.of("unknown", "cell"))), List.of()));
    }

    @Test void boundedPatternsRejectBacktrackingAndUnboundedExpressions() {
        assertDoesNotThrow(() -> new EditorHooks.Pattern("todo ", false, true));
        assertDoesNotThrow(() -> new EditorHooks.Pattern("\\d{3} ", true, true));
        for (String pattern : List.of("(a+)+", ".*", "a{9999999}", "a|b", "[a-z]+")) assertThrows(IllegalArgumentException.class, () -> new EditorHooks.Pattern(pattern, true, true));
    }
    @Test void uiRejectsDuplicateIdsAndAggregateTextEvenInRootTable() {
        var child = UiNode.leaf("same", UiNode.Kind.LABEL, "Text", "");
        assertThrows(IllegalArgumentException.class, () -> new UiNode("root", UiNode.Kind.VBOX, "", "", true, true, false, 0, 100, List.of(), List.of(), List.of(), List.of(child, child)));
        var rows = new ArrayList<UiNode.Row>(); for (int i = 0; i < 65; i++) rows.add(new UiNode.Row("row" + i, Map.of("column", "x".repeat(4096))));
        assertThrows(IllegalArgumentException.class, () -> new UiNode("table", UiNode.Kind.TABLE_VIEW, "", "", true, true, false, 0, 100, List.of(), List.of(new UiNode.Column("column", "Column", true)), rows, List.of()));
    }
    @Test void liveModelRejectsGapsDanglingFieldReferencesAndUnboundedImages() {
        var layout = new DocumentModelV2.Layout(new PluginModelExport.Page("A4", "PORTRAIT", 72, 72, 72, 72), List.of());
        var style = new PluginModelExport.Text("black", "transparent", "Serif", 14, "REGULAR", "NORMAL", false, false, null, null);
        assertThrows(IllegalArgumentException.class, () -> new DocumentModelV2.Model("ab", List.of(new PluginModelExport.Run(1, 1, style, null, null)), 0, layout, List.of(), Map.of(), List.of(), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new DocumentImageStreamEdit("doc", 1, "upload", 0, 0, "image/png", 16777217, "0".repeat(64), 0, "", false));
    }
}
