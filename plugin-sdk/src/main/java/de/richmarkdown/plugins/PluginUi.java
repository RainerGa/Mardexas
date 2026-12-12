/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.concurrent.*;
/** Independent native UI service contract. */
public interface PluginUi {
    default CompletionStage<Void> showInteractivePreview(PluginRenderersV2.Preview preview) { return unavailable(); }
    default CompletionStage<Void> publishUiView(UiView view) { return unavailable(); }
    default CompletionStage<DialogResult> showDialog(DialogSpec dialog) { return unavailable(); }
    private static <T> CompletionStage<T> unavailable() { return CompletableFuture.failedFuture(new UnsupportedOperationException("Host UI unavailable")); }
}
