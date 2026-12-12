/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.demo;

import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginSettings;
import java.util.List;

/** Incompatible setting type plus a new field; reading must preserve the older stored values. */
public final class HostSettingsUpgradeFixture extends HostStressFixture {
    @Override public PluginContributions contributions() {
        return new PluginContributions(super.contributions().commands(), List.of(), new PluginSettings.Schema(List.of(
                new PluginSettings.Field("count", "Enabled", PluginSettings.Type.BOOLEAN, "false", null, null, List.of()),
                new PluginSettings.Field("caption", "Caption", PluginSettings.Type.TEXT, "Grüße 日本語", null, null, List.of()))));
    }
}
