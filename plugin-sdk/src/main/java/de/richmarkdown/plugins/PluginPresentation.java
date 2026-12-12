/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/** Trusted host extension and isolated plugin context share these typed v2 presentation services. */
public interface PluginPresentation {
    default CompletionStage<Void> replaceOverlays(EditorOverlays layer) { return unavailable(); }
    default CompletionStage<Void> replaceWidgets(EditorWidgetContribution widgets) { return unavailable(); }
    default CompletionStage<Void> replaceFoldRanges(EditorFoldRanges folds) { return unavailable(); }
    private static <T> CompletionStage<T> unavailable() {
        return CompletableFuture.failedFuture(new UnsupportedOperationException("Host does not support v2 presentation"));
    }
}
