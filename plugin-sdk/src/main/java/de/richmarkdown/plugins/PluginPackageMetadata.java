/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.HashSet;
import java.util.Set;

/** Versioned signed metadata without changing the frozen v1 manifest record shape. */
public record PluginPackageMetadata(PluginManifest manifest, Set<String> optionalPermissions) {
    /** Signed labels and examples for the host's network configuration dialog.
     * The service parameter is visible to the plugin; credentials are broker-only. */
    public record NetworkConfiguration(String title, String endpointExample, String parameterLabel, String parameterExample) {
        public NetworkConfiguration {
            for (String value : java.util.List.of(title, endpointExample, parameterLabel, parameterExample)) {
                if (value.isBlank() || value.length() > 256 || value.codePoints().anyMatch(Character::isISOControl))
                    throw new IllegalArgumentException("Invalid network configuration description");
            }
            new PluginExternalServices.HttpRequest("host", endpointExample, "POST", "application/json", "");
        }
    }

    /** Validates optional, independently consented permissions. */
    public PluginPackageMetadata {
        java.util.Objects.requireNonNull(manifest);
        optionalPermissions = Set.copyOf(optionalPermissions);
        if ((manifest.apiVersion() == 1 && !optionalPermissions.isEmpty())
                || !PluginManifest.supportedPermissions(manifest.apiVersion()).containsAll(optionalPermissions)
                || optionalPermissions.stream().anyMatch(manifest.permissions()::contains)) {
            throw new IllegalArgumentException("Invalid optional permissions");
        }
    }

    /** Resolves optional grants against both administrator policy and host consent. */
    public PluginManifest authorize(PluginPolicy policy, Set<String> consent) {
        policy.authorize(manifest);
        if (manifest.apiVersion() == 2 && !consent.containsAll(manifest.permissions())) {
            throw new SecurityException("Required v2 capabilities lack host consent");
        }
        var granted = new HashSet<>(manifest.permissions());
        optionalPermissions.stream().filter(policy.permissions()::contains).filter(consent::contains).forEach(granted::add);
        // Optional capability families degrade together when a prerequisite is denied.
        prune(granted, "content.fields", Set.of("content.model"));
        prune(granted, "content.resources", Set.of("content.model", "content.fields"));
        prune(granted, "file.stream", Set.of("file.export", "document.read", "content.model", "content.fields", "content.resources"));
        prune(granted, "content.source", Set.of("file.stream"));
        return new PluginManifest(manifest.id(), manifest.version(), manifest.apiVersion(), manifest.publisher(),
                manifest.entryPoint(), granted);
    }

    private static void prune(Set<String> grants, String permission, Set<String> dependencies) {
        if (!grants.containsAll(dependencies)) grants.remove(permission);
    }
}
