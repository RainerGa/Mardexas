/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Separate v2 service contract; inherits all binary compatible document services. */
public interface PluginContextV2 extends PluginContext, PluginExternalServices, PluginWorkspace, PluginPresentation, PluginUi, PluginLiveModel, EditorHooks.Host {
    /** Effective grants negotiated at activation. */
    HostCapabilities capabilities();
}
