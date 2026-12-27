/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Separate v2 service contract; inherits all binary compatible document services. */
public interface PluginContextV2 extends PluginContext, PluginExternalServices, PluginWorkspace, PluginPresentation, PluginUi, PluginLiveModel, EditorHooks.Host {
    /** Reads one volatile value for the current plugin session. Requires a live document callback. */
    default java.util.concurrent.CompletionStage<PluginSessionData> readSession(String key) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Session unavailable"));
    }

    /** Replaces a value at its expected revision. An empty value releases the payload. */
    default java.util.concurrent.CompletionStage<PluginSessionData> writeSession(PluginSessionData value) {
        return java.util.concurrent.CompletableFuture.failedFuture(new UnsupportedOperationException("Session unavailable"));
    }

    /** Effective grants negotiated at activation. */
    HostCapabilities capabilities();
}
