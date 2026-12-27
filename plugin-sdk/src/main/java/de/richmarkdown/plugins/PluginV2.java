/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Isolated entry point for the independent second major contract. */
public interface PluginV2 extends Plugin {
    /** Activates with effective, host-approved capabilities. */
    CompletionStage<Void> activate(PluginContextV2 context, HostCapabilities capabilities);

    /** Requests the right-docked view for this document, including after runner replacement. */
    default CompletionStage<Void> onShowView(String documentId) {
        return CompletableFuture.completedFuture(null);
    }

    /** Receives only host-confirmed, revision-checked widget actions. */
    default CompletionStage<Void> onWidgetAction(WidgetActionEvent event) {
        return CompletableFuture.completedFuture(null);
    }

    /** Receives throttled native tool, status and command events. */
    default CompletionStage<Void> onUiEvent(UiEvent event) { return CompletableFuture.completedFuture(null); }

    default CompletionStage<EditorHooks.Result> onEditorHook(EditorHooks.Request request) { return CompletableFuture.completedFuture(EditorHooks.Result.declined()); }
    default CompletionStage<Void> onDocumentEventV2(DocumentEventV2 event) { return CompletableFuture.completedFuture(null); }
    default CompletionStage<String> onFieldRefresh(DocumentModelV2.Field field) { return CompletableFuture.completedFuture(field.value()); }

    default CompletionStage<PluginRenderersV2.Result> renderV2(PluginRenderersV2.Request request) {
        return CompletableFuture.completedFuture(new PluginRenderersV2.Result(false, java.util.List.of()));
    }

    /** Receives the result of a broker-owned asynchronous HTTP request. */
    default CompletionStage<Void> onHttpResult(PluginExternalServices.AsyncHttpResult result) {
        return CompletableFuture.completedFuture(null);
    }

    /** Receives only bounded broker-attributed requests from active signed peers. */
    default CompletionStage<PluginExternalServices.Reply> onServiceCall(PluginExternalServices.Invocation request) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Service unavailable"));
    }

    /** A v2 implementation cannot accidentally activate through a v1 host. */
    @Override
    default CompletionStage<Void> activate(PluginContext context) {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("API v2 handshake required"));
    }
}
