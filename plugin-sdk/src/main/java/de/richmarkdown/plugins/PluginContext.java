/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.concurrent.CompletionStage;

/** Asynchronous services scoped to a single plugin and its granted capabilities. */
public interface PluginContext {
    /** Revision 10: reads captured model JSON bytes during exportSource only, with independent consent. */
    default CompletionStage<PluginSourceExport.Chunk> readExportSource(PluginSourceExport.Read request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Source export unavailable"));
    }
    /** Revision 8: writes one bounded export block, acknowledging its exact exclusive byte offset. */
    default java.util.concurrent.CompletionStage<Integer> writeExportChunk(PluginStreamExport.Write request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Stream export unavailable"));
    }
    /** Reads a bounded asset slice during exportResources only. No path or URL is accepted. */
    default CompletionStage<PluginResources.Chunk> readExportResource(PluginResources.Read request) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Export resources unavailable"));
    }

    /** Reads this plugin's settings after activation has returned its schema. Requires the settings grant. */
    default CompletionStage<PluginSettings.Snapshot> readSettings() {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Settings unavailable"));
    }

    /** Replaces this plugin's settings atomically if the expected settings revision still matches. */
    default CompletionStage<PluginSettings.Snapshot> writeSettings(PluginSettings.Update update) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Settings unavailable"));
    }

    /**
     * Obtains an immutable snapshot of an authorized document with at most 65,536 UTF-16 code units.
     * Larger documents require range reads. Hosts must reject oversized snapshots before serialization.
     */
    CompletionStage<DocumentSnapshot> readDocument(String documentId);

    /** Reads the current caret without changing selection. Requires document.caret.read. */
    default CompletionStage<DocumentCaret> readDocumentCaret(String documentId) {
        return java.util.concurrent.CompletableFuture.failedFuture(
                new UnsupportedOperationException("Caret reads unavailable"));
    }

    /**
     * Reads at most 65,536 code units without splitting surrogate pairs. A zero-length range obtains
     * revision and length. Compare revisions across chunks; a changed revision requires restarting the read.
     * Hosts supporting larger documents must override this convenience implementation.
     */
    default CompletionStage<DocumentSlice> readDocumentRange(String documentId, int start, int end) {
        if (start < 0 || end < start || end - start > DocumentSlice.MAX_TEXT_LENGTH) {
            return java.util.concurrent.CompletableFuture.failedFuture(new IllegalArgumentException("Invalid range"));
        }
        return readDocument(documentId).thenApply(snapshot -> DocumentSlice.from(snapshot, start, end));
    }

    /** Replaces this plugin's plain-text panels and diagnostics for a current document revision. */
    default CompletionStage<Void> publishView(PluginView view) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Views unavailable"));
    }

    /** Applies allowed text style changes as one revision-checked undo step. */
    default CompletionStage<Long> applyFormatting(DocumentFormatting formatting) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Formatting unavailable"));
    }

    /** Applies complete-paragraph style changes as one undo step. Requires document.paragraphs. */
    default CompletionStage<Long> applyParagraphFormatting(DocumentParagraphFormatting formatting) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Paragraph formatting unavailable"));
    }

    /** Reads a bounded table in plain text, or an absent-table result. Requires document.structure. */
    default CompletionStage<DocumentTable.Snapshot> readTable(DocumentPosition query) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Tables unavailable"));
    }

    /** Reads typed cell styles/links in a bounded table. Requires document.structure. Legacy readTable remains plain text. */
    default CompletionStage<DocumentTable.Snapshot> readRichTable(DocumentPosition query) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Rich tables unavailable"));
    }

    /** Reads a revision-bound page of image, block and link metadata. Requires document.structure. */
    default CompletionStage<DocumentObjects> readObjects(DocumentObjects.Query query) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Object metadata unavailable"));
    }

    /** Reads a revision-bound page of paragraph metadata. Requires document.structure. */
    default CompletionStage<DocumentStructure> readStructure(DocumentStructure.Query query) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Structure unavailable"));
    }

    /** Edits a bounded table in one undo step. Requires document.tables; cell styles/links also require their own grants. */
    default CompletionStage<Long> applyTableEdit(DocumentTableEdit edit) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Tables unavailable"));
    }

    /** Applies links to existing text or images. Requires document.links, independent of character formatting. */
    default CompletionStage<Long> applyLinks(DocumentLinks links) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Links unavailable"));
    }

    /** Inserts/replaces/removes an image using bounded RGBA data. Requires document.images. */
    default CompletionStage<Long> applyImageEdit(DocumentImageEdit edit) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Images unavailable"));
    }

    /** Inserts/replaces/removes a literal atomic block. Requires document.blocks. */
    default CompletionStage<Long> applyBlockEdit(DocumentBlockEdit edit) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Blocks unavailable"));
    }

    /** Executes a typed built-in action. Requires document.history or document.selection, according to its kind. */
    default CompletionStage<DocumentCommand.Result> executeDocumentCommand(DocumentCommand command) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Document commands unavailable"));
    }

    /**
     * Applies an entire revision-checked edit as one undo step. Deleting/replacing native images or
     * blocks additionally requires their object grant. Use applyBlockEdit to create native blocks.
     */
    CompletionStage<Long> applyEdit(DocumentEdit edit);
}
