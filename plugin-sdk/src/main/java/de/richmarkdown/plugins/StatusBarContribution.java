/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** At most two compact slots per registration; only curated host icons. */
public record StatusBarContribution(String id, String text, String iconId, String tooltip, String actionId) {
    public StatusBarContribution {
        id = V2Checks.id(id); text = V2Checks.text(text, 128); tooltip = V2Checks.text(tooltip, 1024); actionId = V2Checks.text(actionId, 128);
        if (!actionId.isEmpty()) V2Checks.id(actionId);
        if (!java.util.Set.of("", "check", "edit", "search", "info", "warning", "refresh", "settings").contains(iconId)) throw new IllegalArgumentException("Unknown host icon");
    }
}
