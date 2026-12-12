/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.api;

import de.richmarkdown.plugins.PluginResources;

/** Host-owned scope shared by immutable model and source exports. */
interface PluginExportBundle {
    String documentId();
    long revision();
    String exportId();
    Object generation();
    PluginResources.Chunk read(PluginResources.Read request);
}
