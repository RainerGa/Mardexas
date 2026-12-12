/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import de.richmarkdown.plugins.*;
import java.io.IOException;

/** Strict schemas before record construction; constructors enforce per-record budgets and value constraints. */
final class PluginPresentationWire {
    private PluginPresentationWire() { }
    static EditorOverlays overlays(JsonElement value) throws IOException { return PluginV2Wire.read(value, EditorOverlays.class); }
    static EditorWidgetContribution widgets(JsonElement value) throws IOException { return PluginV2Wire.read(value, EditorWidgetContribution.class); }
    static EditorFoldRanges folds(JsonElement value) throws IOException { return PluginV2Wire.read(value, EditorFoldRanges.class); }
}
