/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Map;

/** Stable host command allowlist. Commands currently accept no arguments. */
public record HostCommand(String documentId, String commandId, Map<String,String> args) {
    public static final Map<String,String> ALLOWLIST = Map.ofEntries(
        Map.entry("menu.findNext", "host.commands.search"),
        Map.entry("menu.selectAll", "host.commands.navigation"),
        Map.entry("edit.uppercase", "host.commands.editing"), Map.entry("edit.lowercase", "host.commands.editing"),
        Map.entry("edit.duplicateParagraph", "host.commands.editing"), Map.entry("edit.removeLinks", "host.commands.editing"),
        Map.entry("tabs.new", "host.commands.tabs"), Map.entry("tabs.next", "host.commands.tabs"), Map.entry("tabs.previous", "host.commands.tabs"),
        Map.entry("menu.print", "host.commands.print"));
    public HostCommand {
        V2Checks.id(documentId); V2Checks.id(commandId); args = Map.copyOf(args);
        if (!ALLOWLIST.containsKey(commandId) || !args.isEmpty()) throw new IllegalArgumentException("Host command or arguments not allowed");
    }
    public String requiredPermission() { return ALLOWLIST.get(commandId); }
}
