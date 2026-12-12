/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Set;
/** Independent v2 command metadata, leaving the frozen v1 command record intact. */
public record UiCommand(String id, Kind kind, String radioGroup, String iconId, String preferredShortcut,
        MenuAnchor menuAnchor, Set<PluginContributions.Location> locations, State state) {
    public enum Kind { ACTION, TOGGLE, RADIO }
    public enum MenuAnchor { FILE, EDIT, VIEW, INSERT, FORMAT, TOOLS, PLUGINS }
    public record State(boolean enabled, boolean visible, boolean selected, String label, String description) {
        public State { label = V2Checks.text(label, 128); description = V2Checks.text(description, 1024); if (label.isBlank()) throw new IllegalArgumentException("Empty command label"); }
    }
    public UiCommand {
        id = V2Checks.id(id); java.util.Objects.requireNonNull(kind); java.util.Objects.requireNonNull(menuAnchor); java.util.Objects.requireNonNull(state);
        radioGroup = V2Checks.text(radioGroup, 128); iconId = V2Checks.text(iconId, 128); preferredShortcut = V2Checks.text(preferredShortcut, 64);
        locations = Set.copyOf(locations);
        if (!Set.of("", "check", "edit", "search", "info", "warning", "refresh", "settings").contains(iconId)) throw new IllegalArgumentException("Unknown host icon");
        if (!preferredShortcut.isEmpty() && !preferredShortcut.matches("(Shortcut|Ctrl|Alt|Shift)(\\+(Ctrl|Alt|Shift))*\\+[A-Z0-9]")) throw new IllegalArgumentException("Invalid shortcut");
        if (kind == Kind.RADIO) V2Checks.id(radioGroup);
    }
}
