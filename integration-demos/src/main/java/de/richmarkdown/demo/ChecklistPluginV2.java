/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.plugins.*;
import java.util.*;
import java.util.concurrent.*;

/** SDK-only reference plugin. Package this class separately; the host never instantiates it. */
public final class ChecklistPluginV2 implements PluginV2 {
    private PluginContextV2 context;
    public static final Set<String> PERMISSIONS = Set.of("commands", "document.read", "document.edit", "document.format", "document.paragraphs", "markdown.render.v2", "editor.widgets",
            "editor.overlays", "ui.panels", "ui.statusbar", "ui.dialogs", "document.fields", "document.layout",
            "workspace.documents", "workspace.tabs", "preview.render.v2");
    @Override public CompletionStage<Void> activate(PluginContextV2 supplied, HostCapabilities capabilities) {
        context = supplied; return CompletableFuture.completedFuture(null);
    }
    @Override public PluginContributions contributions() {
        return new PluginContributions(List.of(command("checklist", "Checklist tools"), command("workspace", "Inspect workspace"),
                command("dialog", "Checklist dialog"), command("preview", "Interactive checklist preview")));
    }
    private static PluginContributions.Command command(String id, String label) {
        return new PluginContributions.Command(id, label, Set.of(PluginContributions.Location.MENU, PluginContributions.Location.TOOLBAR));
    }
    @Override public PluginRenderers.Catalog renderers() {
        return new PluginRenderers.Catalog(List.of(new PluginRenderers.Provider("checklist", "Checklist", PluginRenderers.Kind.PREVIEW, 1), new PluginRenderers.Provider("markdown", "Checklist Markdown", PluginRenderers.Kind.MARKDOWN, 1)));
    }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        return switch (command.id()) {
            case "checklist" -> refresh(command.documentId());
            case "workspace" -> inspect(command.documentId());
            case "dialog" -> context.showDialog(new DialogSpec(command.documentId(), "task", "Checklist note",
                    UiNode.leaf("note", UiNode.Kind.TEXT_FIELD, "Note", ""), "Apply", "Cancel", 30000))
                    .thenCompose(result -> result.confirmed() ? publish(command.documentId(), "Note: " + result.values().getOrDefault("note", "")) : CompletableFuture.completedFuture(null));
            case "preview" -> context.readDocument(command.documentId()).thenCompose(document -> context.showInteractivePreview(
                    new PluginRenderersV2.Preview(document.documentId(), document.revision(), "preview", "Checklist preview",
                            UiNode.leaf("done", UiNode.Kind.CHECK_BOX, "First task completed", document.text().startsWith("- [x]") ? "true" : "false"))));
            default -> CompletableFuture.failedFuture(new IllegalArgumentException("Unknown command"));
        };
    }
    private CompletionStage<Void> refresh(String id) {
        return context.readDocument(id).thenCompose(document -> {
            var query = new DocumentModelV2.Query(id, document.revision());
            return context.readFields(query).thenCompose(fields -> context.readLayout(query).thenCompose(layout -> {
                var widgets = document.text().isEmpty() ? List.<EditorWidgetContribution.Widget>of()
                        : List.of(new EditorWidgetContribution.Widget("first", 0, EditorWidgetContribution.Kind.CHECKBOX,
                                "First task", document.text().startsWith("- [x]"), !document.readOnly(), "Toggle the first task"));
                var ranges = document.text().isEmpty() ? List.<EditorOverlays.Range>of()
                        : List.of(new EditorOverlays.Range(0, document.text().offsetByCodePoints(0, 1), 0, "", "#e8f4ff",
                                EditorOverlays.UnderlineStyle.NONE, false, 1, "Checklist task"));
                return context.replaceWidgets(new EditorWidgetContribution(id, document.revision(), widgets))
                        .thenCompose(ignored -> context.replaceOverlays(new EditorOverlays(id, document.revision(), "checklist", false, ranges)))
                        .thenCompose(ignored -> publish(id, "Fields: " + fields.size() + "; page: " + layout.page().size()));
            }));
        });
    }
    private CompletionStage<Void> publish(String id, String text) {
        return context.publishUiView(new UiView(id, "checklist", "Checklist", UiView.Dock.RIGHT, true,
                UiNode.leaf("summary", UiNode.Kind.LABEL, text, ""), List.of(),
                List.of(new StatusBarContribution("checklist", "Checklist ready", "check", text, ""))));
    }
    private CompletionStage<Void> inspect(String id) {
        return context.workspace(new PluginWorkspace.Request(id, PluginWorkspace.Operation.LIST, "", "", "", 0)).thenCompose(list -> {
            CompletionStage<String> report = CompletableFuture.completedFuture("Workspace report\n");
            for (var document : list.documents()) report = report.thenCompose(text -> context.workspace(
                    new PluginWorkspace.Request(id, PluginWorkspace.Operation.READ_DOCUMENT, document.id(), "", "", 0))
                    .thenApply(read -> text + document.title() + ":\n" + read.content() + (read.eof() ? "\n" : "\n[continued]\n")));
            return report.thenCompose(text -> context.workspace(new PluginWorkspace.Request(id, PluginWorkspace.Operation.NEW_TAB, "", "", text, 0))).thenApply(result -> null);
        });
    }
    @Override public CompletionStage<Void> onWidgetAction(WidgetActionEvent event) {
        return toggle(event.documentId(), event.revision(), event.selected());
    }
    private CompletionStage<Void> toggle(String id, long revision, boolean selected) {
        return context.readDocument(id).thenCompose(document -> {
            if (document.revision() != revision) return CompletableFuture.failedFuture(new IllegalStateException("Stale checklist"));
            boolean marker = document.text().startsWith("- [ ]") || document.text().startsWith("- [x]");
            var edit = marker ? new TextEdit(3, 4, selected ? "x" : " ") : new TextEdit(0, 0, selected ? "- [x] " : "- [ ] ");
            return context.applyEdit(new DocumentEdit(id, revision, List.of(edit))).thenCompose(next -> refresh(id));
        });
    }
    @Override public CompletionStage<Void> onUiEvent(UiEvent event) {
        if (!event.viewId().equals("preview")) return CompletableFuture.completedFuture(null);
        return context.readDocument(event.documentId()).thenCompose(document -> toggle(document.documentId(), document.revision(), Boolean.parseBoolean(event.values().get("done"))));
    }
    @Override public CompletionStage<PluginRenderersV2.Result> renderV2(PluginRenderersV2.Request request) {
        var blocks = request.source().lines().limit(1024).map(line -> {
            // Native literal checklist markers are escaped by the host Markdown writer.
            if (line.startsWith("\\- \\[ \\] ")) line = "- [ ] " + line.substring(9);
            else if (line.startsWith("\\- \\[x\\] ")) line = "- [x] " + line.substring(9);
            boolean checklist = line.startsWith("- [ ] ") || line.startsWith("- [x] ");
            return new PluginRenderersV2.Block(checklist ? PluginRenderersV2.Kind.CHECKBOX : PluginRenderersV2.Kind.PARAGRAPH,
                    0, 1, line.startsWith("- [x]"), "", "", List.of(new PluginRenderersV2.Run(checklist ? line.substring(6) : line,
                            false, false, false, false, false, "")), List.of());
        }).toList();
        return CompletableFuture.completedFuture(new PluginRenderersV2.Result(true, blocks));
    }
    @Override public void close() { }
}
