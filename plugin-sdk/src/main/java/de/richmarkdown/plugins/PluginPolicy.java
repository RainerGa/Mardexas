/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.security.PublicKey;
import java.util.Map;
import java.util.Set;

/** Immutable administrator-supplied trust policy. Empty policy denies every package. */
public record PluginPolicy(Map<String, PublicKey> publishers, Set<String> allowedIds,
        Set<String> blockedIds, Set<String> permissions) {
    /** The effective trust policy does not authorize the signed manifest. */
    public static final class DeniedException extends SecurityException {
        private static final long serialVersionUID = 1L;

        private DeniedException() { super("Plugin denied by administrator policy"); }
    }

    /** Takes defensive copies of trust and capability sets. */
    public PluginPolicy {
        publishers = Map.copyOf(publishers);
        allowedIds = Set.copyOf(allowedIds);
        blockedIds = Set.copyOf(blockedIds);
        permissions = Set.copyOf(permissions);
    }

    /** Adds explicit per-plugin network origins and path subtrees without changing the v1 record shape. */
    public PluginServicePolicy withExternalServices(Map<String,Set<PluginServicePolicy.Endpoint>> http) {
        return new PluginServicePolicy(this, http);
    }

    /** Rejects packages outside the administrator's explicit allowlist. */
    public void authorize(PluginManifest manifest) {
        if (!publishers.containsKey(manifest.publisher()) || !allowedIds.contains(manifest.id())
                || blockedIds.contains(manifest.id()) || !permissions.containsAll(manifest.permissions())) {
            throw new DeniedException();
        }
    }
}
