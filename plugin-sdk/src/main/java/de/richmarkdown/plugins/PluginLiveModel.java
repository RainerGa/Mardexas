/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.*;
import java.util.concurrent.*;
/** Complete live-document services; custom hosts opt into individual methods. */
public interface PluginLiveModel {
    default CompletionStage<DocumentModelV2.Snapshot> readDocumentModel(DocumentModelV2.Query query) { return unavailable(); }
    default CompletionStage<Long> importDocumentModel(DocumentModelV2.Transaction edit) { return unavailable(); }
    default CompletionStage<List<DocumentModelV2.Field>> readFields(DocumentModelV2.Query query) { return unavailable(); }
    default CompletionStage<Long> editField(DocumentModelV2.FieldEdit edit) { return unavailable(); }
    default CompletionStage<DocumentModelV2.Layout> readLayout(DocumentModelV2.Query query) { return unavailable(); }
    default CompletionStage<Long> editLayout(DocumentModelV2.LayoutEdit edit) { return unavailable(); }
    default CompletionStage<Map<String,String>> readMetadata(DocumentModelV2.Query query) { return unavailable(); }
    default CompletionStage<Long> editMetadata(DocumentModelV2.MetadataEdit edit) { return unavailable(); }
    default CompletionStage<List<DocumentModelV2.Annotation>> readAnnotations(DocumentModelV2.Query query) { return unavailable(); }
    default CompletionStage<Long> editAnnotations(DocumentModelV2.AnnotationsEdit edit) { return unavailable(); }
    default CompletionStage<Long> uploadImage(DocumentImageStreamEdit edit) { return unavailable(); }
    private static <T> CompletionStage<T> unavailable() { return CompletableFuture.failedFuture(new UnsupportedOperationException("Host live model unavailable")); }
}
