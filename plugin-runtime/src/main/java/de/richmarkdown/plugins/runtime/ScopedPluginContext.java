/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.util.Map;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** Trusted routing only. Each underlying host context still checks its own effective capabilities. */
final class ScopedPluginContext implements PluginContext, PluginWorkspace, EditorHooks.Host, PluginLiveModel, PluginPresentation, PluginUi, PluginDocumentReads.Provider {
    private final Map<String, ? extends java.util.function.Supplier<PluginContext>> contexts;
    ScopedPluginContext(Map<String, ? extends java.util.function.Supplier<PluginContext>> contexts) { this.contexts = contexts; }
    private <T> CompletionStage<T> call(String id, Function<PluginContext, CompletionStage<T>> operation) {
        try {
            var scope = contexts.get(id);
            if (scope == null) throw new SecurityException("Document registration revoked");
            return operation.apply(scope.get()).thenApply(result -> {
                // A sibling can keep the process alive after this document was closed.
                // Do not deliver a late host result through that surviving transport.
                if (contexts.get(id) != scope) throw new SecurityException("Document registration revoked");
                scope.get(); // Also checks disposal before the registration leaves the routing map.
                return result;
            });
        } catch (RuntimeException failure) { return java.util.concurrent.CompletableFuture.failedFuture(failure); }
    }
    private static PluginWorkspace workspace(PluginContext context) {
        if (context instanceof PluginWorkspace workspace) return workspace;
        throw new UnsupportedOperationException("Workspace unavailable");
    }
    @Override public CompletionStage<PluginWorkspace.Result> workspace(PluginWorkspace.Request request) {
        return call(request.documentId(), context -> workspace(context).workspace(request));
    }
    @Override public CompletionStage<WorkspaceAutomation.Result> automateWorkspace(WorkspaceAutomation.Request request) {
        return call(request.documentId(), context -> workspace(context).automateWorkspace(request));
    }
    @Override public CompletionStage<Boolean> executeHostCommand(HostCommand request) {
        return call(request.documentId(), context -> workspace(context).executeHostCommand(request));
    }
    private static PluginLiveModel live(PluginContext context) {
        if (context instanceof PluginLiveModel live) return live;
        throw new UnsupportedOperationException("Host live model unavailable");
    }
    @Override public CompletionStage<DocumentModelV2.Snapshot> readDocumentModel(DocumentModelV2.Query request) { return call(request.documentId(), context -> live(context).readDocumentModel(request)); }
    @Override public CompletionStage<Long> importDocumentModel(DocumentModelV2.Transaction request) { return call(request.documentId(), context -> live(context).importDocumentModel(request)); }
    @Override public CompletionStage<java.util.List<DocumentModelV2.Field>> readFields(DocumentModelV2.Query request) { return call(request.documentId(), context -> live(context).readFields(request)); }
    @Override public CompletionStage<Long> editField(DocumentModelV2.FieldEdit request) { return call(request.query().documentId(), context -> live(context).editField(request)); }
    @Override public CompletionStage<DocumentModelV2.Layout> readLayout(DocumentModelV2.Query request) { return call(request.documentId(), context -> live(context).readLayout(request)); }
    @Override public CompletionStage<Long> editLayout(DocumentModelV2.LayoutEdit request) { return call(request.query().documentId(), context -> live(context).editLayout(request)); }
    @Override public CompletionStage<java.util.Map<String,String>> readMetadata(DocumentModelV2.Query request) { return call(request.documentId(), context -> live(context).readMetadata(request)); }
    @Override public CompletionStage<Long> editMetadata(DocumentModelV2.MetadataEdit request) { return call(request.query().documentId(), context -> live(context).editMetadata(request)); }
    @Override public CompletionStage<java.util.List<DocumentModelV2.Annotation>> readAnnotations(DocumentModelV2.Query request) { return call(request.documentId(), context -> live(context).readAnnotations(request)); }
    @Override public CompletionStage<Long> editAnnotations(DocumentModelV2.AnnotationsEdit request) { return call(request.query().documentId(), context -> live(context).editAnnotations(request)); }
    @Override public CompletionStage<Long> uploadImage(DocumentImageStreamEdit request) { return call(request.documentId(), context -> live(context).uploadImage(request)); }
    @Override public CompletionStage<Void> registerHooks(EditorHooks.Registration registration) {
        return call(registration.documentId(), context -> context instanceof EditorHooks.Host host ? host.registerHooks(registration)
                : java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Hooks unavailable")));
    }
    private static PluginUi ui(PluginContext context) {
        if (context instanceof PluginUi ui) return ui;
        throw new UnsupportedOperationException("Host UI unavailable");
    }
    @Override public CompletionStage<Void> showInteractivePreview(PluginRenderersV2.Preview preview) { return call(preview.documentId(), context -> ui(context).showInteractivePreview(preview)); }
    @Override public CompletionStage<Void> publishUiView(UiView view) { return call(view.documentId(), context -> ui(context).publishUiView(view)); }
    @Override public CompletionStage<DialogResult> showDialog(DialogSpec dialog) { return call(dialog.documentId(), context -> ui(context).showDialog(dialog)); }
    private static PluginPresentation presentation(PluginContext context) {
        if (context instanceof PluginPresentation presentation) return presentation;
        throw new UnsupportedOperationException("Host presentation unavailable");
    }
    @Override public CompletionStage<Void> replaceOverlays(EditorOverlays layer) {
        return call(layer.documentId(), context -> presentation(context).replaceOverlays(layer));
    }
    @Override public CompletionStage<Void> replaceWidgets(EditorWidgetContribution widgets) {
        return call(widgets.documentId(), context -> presentation(context).replaceWidgets(widgets));
    }
    @Override public CompletionStage<Void> replaceFoldRanges(EditorFoldRanges folds) {
        return call(folds.documentId(), context -> presentation(context).replaceFoldRanges(folds));
    }
    @Override public CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read request) {
        return call(request.documentId(), context -> context.readExportSource(request));
    }
    @Override public CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write request) {
        return call(request.documentId(), context -> context.writeExportChunk(request));
    }
    @Override public CompletionStage<PluginResources.Chunk> readExportResource(PluginResources.Read request) {
        return call(request.documentId(), context -> context.readExportResource(request));
    }
    @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
        return call(id, context -> context.readDocument(id));
    }
    @Override public CompletionStage<DocumentSnapshot> readDocumentV2(String id) {
        return call(id, context -> context instanceof PluginDocumentReads.Provider provider
                ? provider.readDocumentV2(id) : context.readDocument(id));
    }
    @Override public CompletionStage<de.richmarkdown.plugins.DocumentCaret> readDocumentCaret(String id) {
        return call(id, context -> context.readDocumentCaret(id));
    }

    @Override public CompletionStage<DocumentSlice> readDocumentRange(String id, int start, int end) {
        return call(id, context -> context.readDocumentRange(id, start, end));
    }
    @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) {
        return call(edit.documentId(), context -> context.applyEdit(edit));
    }
    @Override public CompletionStage<Long> applyFormatting(DocumentFormatting formatting) {
        return call(formatting.documentId(), context -> context.applyFormatting(formatting));
    }
    @Override public CompletionStage<Long> applyParagraphFormatting(DocumentParagraphFormatting formatting) {
        return call(formatting.documentId(), context -> context.applyParagraphFormatting(formatting));
    }
    @Override public CompletionStage<Long> applyTableEdit(DocumentTableEdit edit) {
        return call(edit.documentId(), context -> context.applyTableEdit(edit));
    }
    @Override public CompletionStage<DocumentTable.Snapshot> readTable(DocumentPosition query) {
        return call(query.documentId(), context -> context.readTable(query));
    }
    @Override public CompletionStage<DocumentTable.Snapshot> readRichTable(DocumentPosition query) {
        return call(query.documentId(), context -> context.readRichTable(query));
    }
    @Override public CompletionStage<DocumentObjects> readObjects(DocumentObjects.Query query) {
        return call(query.documentId(), context -> context.readObjects(query));
    }
    @Override public CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query query) {
        return call(query.documentId(), context -> context.readStructure(query));
    }
    @Override public CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
        return call(command.documentId(), context -> context.executeDocumentCommand(command));
    }
    @Override public CompletionStage<Long> applyLinks(DocumentLinks links) {
        return call(links.documentId(), context -> context.applyLinks(links));
    }
    @Override public CompletionStage<Long> applyImageEdit(DocumentImageEdit edit) {
        return call(edit.documentId(), context -> context.applyImageEdit(edit));
    }
    @Override public CompletionStage<Long> applyBlockEdit(DocumentBlockEdit edit) {
        return call(edit.documentId(), context -> context.applyBlockEdit(edit));
    }
    @Override public CompletionStage<Void> publishView(PluginView view) {
        return call(view.documentId(), context -> context.publishView(view));
    }
}
