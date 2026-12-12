/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Set;

/** Effective capabilities of one activated v2 session, never merely requested permissions. */
public record HostCapabilities(int apiVersion, int revision, Set<String> permissions, int maxMessageBytes) {
    /** Copies grants and bounds negotiated transport allocation. */
    public HostCapabilities {
        permissions = Set.copyOf(permissions);
        if (apiVersion != 2 || !PluginApi.supports(apiVersion, revision)
                || !PluginManifest.supportedPermissions(2).containsAll(permissions)
                || maxMessageBytes < JsonFrames.MAX_BYTES || maxMessageBytes > ChunkedJsonFrames.MAX_MESSAGE_BYTES) {
            throw new IllegalArgumentException("Invalid host capabilities");
        }
    }

    /** Whether the session actually has this capability. */
    public boolean supports(String permission) { return permissions.contains(permission); }
}
