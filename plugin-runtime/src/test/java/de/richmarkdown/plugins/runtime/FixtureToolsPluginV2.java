/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Exercises versioned host services through the actual isolated transport. */
public final class FixtureToolsPluginV2 implements PluginV2 {
    private PluginContextV2 context;
    @Override public CompletionStage<Void> activate(PluginContextV2 supplied, HostCapabilities capabilities) { context = supplied; return CompletableFuture.completedFuture(null); }
    @Override public PluginContributions contributions() { return new PluginContributions(List.of(new PluginContributions.Command("tools", "Tools", Set.of(PluginContributions.Location.MENU)))); }
    @Override public CompletionStage<Void> execute(PluginCommand command) {
        String id = command.documentId(); var query = new DocumentModelV2.Query(id, 1);
        return context.workspace(new PluginWorkspace.Request(id, PluginWorkspace.Operation.LIST, "", "", "", 0))
                .thenCompose(result -> context.executeHostCommand(new HostCommand(id, "menu.selectAll", Map.of())))
                .thenCompose(ignored -> context.readDocumentModel(query)).thenCompose(snapshot -> context.importDocumentModel(new DocumentModelV2.Transaction(id, 1, DocumentModelV2.ImportMode.REPLACE_DOCUMENT, 0, 0, snapshot.model())))
                .thenCompose(ignored -> context.readFields(query)).thenCompose(fields -> context.editField(new DocumentModelV2.FieldEdit(query, DocumentModelV2.FieldOperation.REMOVE, 0, 1, null)))
                .thenCompose(ignored -> context.readLayout(query)).thenCompose(layout -> context.editLayout(new DocumentModelV2.LayoutEdit(query, layout)))
                .thenCompose(ignored -> context.readMetadata(query)).thenCompose(metadata -> context.editMetadata(new DocumentModelV2.MetadataEdit(query, metadata)))
                .thenCompose(ignored -> context.readAnnotations(query)).thenCompose(annotations -> context.editAnnotations(new DocumentModelV2.AnnotationsEdit(query, annotations)))
                .thenCompose(ignored -> context.uploadImage(new DocumentImageStreamEdit(id, 1, "upload", 0, 0, "image/png", 1, "0".repeat(64), 0, "AQ==", true)))
                .thenCompose(ignored -> context.replaceOverlays(new EditorOverlays(id, 1, "layer", false, List.of())))
                .thenCompose(ignored -> context.replaceWidgets(new EditorWidgetContribution(id, 1, List.of())))
                .thenCompose(ignored -> context.replaceFoldRanges(new EditorFoldRanges(id, 1, List.of())))
                .thenCompose(ignored -> context.publishUiView(new UiView(id, "view", "Tool", UiView.Dock.RIGHT, true, UiNode.leaf("root", UiNode.Kind.LABEL, "Tool", ""), List.of(), List.of())))
                .thenCompose(ignored -> context.showDialog(new DialogSpec(id, "dialog", "Input", UiNode.leaf("name", UiNode.Kind.TEXT_FIELD, "Name", ""), "OK", "Cancel", 1000)))
                .thenCompose(result -> {
                    if (!result.confirmed() || !result.values().equals(Map.of("name", "Result"))) throw new AssertionError("Invalid dialog result");
                    return context.registerHooks(new EditorHooks.Registration(id, List.of(), List.of(new EditorHooks.Pattern("x", false, true)), Set.of(EditorHooks.Key.ENTER), true,
                            Set.of(EditorHooks.Lifecycle.WILL_SAVE), 1000, EditorHooks.TimeoutPolicy.ALLOW));
                });
    }
    @Override public CompletionStage<EditorHooks.Result> onEditorHook(EditorHooks.Request request) { return request.text().equals("hang") ? new CompletableFuture<>() : CompletableFuture.completedFuture(new EditorHooks.Result(true, true, "", request.text().toUpperCase(java.util.Locale.ROOT))); }
    @Override public CompletionStage<String> onFieldRefresh(DocumentModelV2.Field field) { return CompletableFuture.completedFuture("Refreshed " + field.value()); }
    @Override public void close() { }
}
