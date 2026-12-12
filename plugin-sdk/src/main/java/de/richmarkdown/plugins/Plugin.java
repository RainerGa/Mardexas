/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.concurrent.CompletionStage;

/** Entry point loaded by a sandboxed plugin runner after package verification. */
public interface Plugin extends AutoCloseable {
    /** Revision 10: immutable model input and asset slices, with revision 8 bounded binary output. */
    default CompletionStage<PluginStreamExport.Result> exportSource(PluginSourceExport.Export request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown source export format"));
    }
    /** Activates this plugin with the capabilities granted by the host. */
    CompletionStage<Void> activate(PluginContext context);

    /** Describes host-rendered command contributions after activation. */
    default PluginContributions contributions() { return new PluginContributions(java.util.List.of()); }

    /** Describes data-only import/export formats (API revision 2), independently of command contributions. */
    default PluginFileFormats.Catalog fileFormats() { return new PluginFileFormats.Catalog(java.util.List.of()); }

    /** Data-only Markdown, preview and print providers (API revision 3). */
    default PluginRenderers.Catalog renderers() { return new PluginRenderers.Catalog(java.util.List.of()); }

    /**
     * Called for an explicitly selected, granted service on the isolated callback worker.
     * Uses the supplied source; additional context services are denied except consented settings reads.
     */
    default CompletionStage<PluginRenderers.Result> render(PluginRenderers.Request request) {
        return java.util.concurrent.CompletableFuture.completedFuture(new PluginRenderers.Result(false, java.util.List.of()));
    }

    /** Rich data-only rendering (revision 4), requiring content.rich and the selected rendering grant. */
    default CompletionStage<PluginDocument.Result> renderDocument(PluginRenderers.Request request) {
        return java.util.concurrent.CompletableFuture.completedFuture(new PluginDocument.Result(false, null));
    }

    /** Binary import/rich document output or Markdown-to-binary export (revision 4). */
    default CompletionStage<PluginBinaryFiles.Content> convertBinaryFile(PluginBinaryFiles.Request request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown binary format"));
    }

    /** Lossless stored-model export (revision 5), requiring separate content.model consent. */
    default CompletionStage<PluginModelExport.Content> exportModel(PluginModelExport.Request request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown model format"));
    }

    /** Stored built-in field configuration (revision 6), with independent content.fields consent. */
    default CompletionStage<PluginModelExport.Content> exportFieldModel(PluginFieldModelExport.Request request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown field model format"));
    }

    /** Exports a stored model with immutable, explicitly granted asset chunks (revision 7). */
    default CompletionStage<PluginModelExport.Content> exportResources(PluginResources.Export request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown resource export format"));
    }

    /** Revision 8 binary export using resource inputs and sequential, independently granted output blocks. */
    default CompletionStage<PluginStreamExport.Result> exportStream(PluginResources.Export request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Unknown stream export format"));
    }

    /** Converts bounded literal text on the isolated callback worker (API revision 2). */
    default CompletionStage<PluginFileFormats.Content> convertFile(PluginFileFormats.Request request) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Unknown file format"));
    }

    /** Executes a contributed command asynchronously in the isolated process. */
    default CompletionStage<Void> execute(PluginCommand command) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Unknown plugin command"));
    }

    /** Receives coalesced lifecycle metadata on the runner callback worker. Read content explicitly if granted. */
    default CompletionStage<Void> onDocumentEvent(DocumentEvent event) {
        return java.util.concurrent.CompletableFuture.completedFuture(null);
    }

    /** Releases plugin-owned resources when the runner shuts down. */
    @Override
    void close();
}
