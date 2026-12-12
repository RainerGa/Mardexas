/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Bounded declarative UI descriptions. Widgets and callbacks remain inside the host. */
public record PluginContributions(List<Command> commands, List<InputRule> inputRules, PluginSettings.Schema settings) {
    /** Creates command contributions without input rules. */
    public PluginContributions(List<Command> commands) { this(commands, List.of()); }
    /** Creates command/input-rule contributions without settings. */
    public PluginContributions(List<Command> commands, List<InputRule> inputRules) {
        this(commands, inputRules, new PluginSettings.Schema(List.of()));
    }
    /** Copies and validates descriptions received from the plugin process. */
    public PluginContributions {
        commands = List.copyOf(commands);
        inputRules = List.copyOf(inputRules);
        // Older API-one packages omit this newly introduced field.
        if (settings == null) settings = new PluginSettings.Schema(List.of());
        new InputRules(inputRules);
        if (commands.size() > 32) throw new IllegalArgumentException("Too many commands");
        Set<String> ids = new HashSet<>();
        for (Command command : commands) {
            if (!ids.add(command.id())) throw new IllegalArgumentException("Duplicate command");
        }
    }

    /** Standard host presentation targets. */
    public enum Location { MENU, CONTEXT_MENU, TOOLBAR, RIBBON, PALETTE }

    /** Command identifiers are namespaced by the host using the verified plugin ID. */
    public record Command(String id, String title, Set<Location> locations) {
        /** Prevents ambiguous identifiers, unbounded labels and control-character spoofing. */
        public Command {
            Objects.requireNonNull(id);
            Objects.requireNonNull(title);
            TextEdit.requireUnicode(title);
            locations = Set.copyOf(locations);
            if (!id.matches("[a-zA-Z][a-zA-Z0-9._-]{0,127}") || title.isBlank()
                    || title.length() > 128 || title.codePoints().anyMatch(c -> Character.isISOControl(c)
                        || Character.getType(c) == Character.FORMAT)) {
                throw new IllegalArgumentException("Invalid command contribution");
            }
        }
    }
}
