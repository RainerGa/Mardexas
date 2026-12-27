/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Set;
import java.util.Objects;

/** Signed metadata inspected before any plugin bytecode is loaded. */
public record PluginManifest(String id, String version, int apiVersion, String publisher,
        String entryPoint, Set<String> permissions) {
    /** Capabilities understood by this SDK version. Unknown grants are rejected. */
    public static final Set<String> SUPPORTED_PERMISSIONS = Set.of("content.source", "file.stream", "content.resources", "content.fields", "content.model", "content.rich", "document.read", "document.edit", "document.format", "document.paragraphs", "document.structure", "document.tables", "document.links", "document.images", "document.blocks", "document.history", "document.selection", "document.caret.read", "document.events", "views", "commands", "input.rules", "settings", "file.import", "file.export", "markdown.render", "preview.render", "print.render");
    /** New grants are admitted only for the separate second major contract. */
    public static final Set<String> V2_PERMISSIONS = Set.of("net.http", "net.http.async", "ipc.services", "markdown.render.v2", "preview.render.v2", "workspace.documents", "workspace.automation", "workspace.automation.edit", "workspace.tabs", "workspace.files.read", "workspace.files.write", "host.commands.search", "host.commands.automation", "host.commands.editing", "host.commands.navigation", "host.commands.tabs", "host.commands.print", "editor.overlays", "editor.widgets", "editor.folding", "ui.commands.v2", "ui.panels", "ui.dialogs", "ui.statusbar", "document.fields", "document.layout", "document.metadata", "document.annotations", "document.model.import", "input.rules.v2", "editor.keyhooks", "editor.interactions", "document.events.v2", "document.lifecycle.hooks");
    /** All known grants, used by policy and optional-permission negotiation. */
    public static Set<String> supportedPermissions(int version) {
        if (version == 1) return SUPPORTED_PERMISSIONS;
        var result = new java.util.HashSet<>(SUPPORTED_PERMISSIONS); result.addAll(V2_PERMISSIONS);
        return Set.copyOf(result);
    }
    /** Validates the stable manifest shape for both major contracts. Unknown permissions fail closed. */
    public PluginManifest {
        Objects.requireNonNull(id);
        Objects.requireNonNull(version);
        Objects.requireNonNull(publisher);
        Objects.requireNonNull(entryPoint);
        TextEdit.requireUnicode(version);
        TextEdit.requireUnicode(publisher);
        permissions = Set.copyOf(permissions);
        if (!id.matches("[a-z][a-z0-9.-]{2,127}") || version.isBlank() || publisher.isBlank()
                || version.length() > 128 || publisher.length() > 128
                || java.util.stream.Stream.of(version, publisher).flatMapToInt(String::codePoints)
                    .anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT)
                || !entryPoint.matches("[A-Za-z_$][A-Za-z0-9_$.]*") || !PluginApi.SUPPORTED_VERSIONS.contains(apiVersion)
                || !supportedPermissions(apiVersion).containsAll(permissions)) {
            throw new IllegalArgumentException("Unsupported plugin manifest");
        }
    }
}
