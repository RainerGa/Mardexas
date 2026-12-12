/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.net.URI;
import java.util.*;

/** Additional immutable administrator policy, composed with the frozen v1 trust-policy record. */
public record PluginServicePolicy(PluginPolicy trust, Map<String,Set<Endpoint>> http) {
    /** An exact origin and path subtree. DNS and certificates of the approved origin must be administrator trusted. */
    public record Endpoint(String origin, String path) {
        public Endpoint {
            var uri = URI.create(origin);
            if (!Set.of("https", "http").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
                    || uri.getFragment() != null || uri.getQuery() != null || !uri.getRawPath().isEmpty()
                    || !uri.toASCIIString().equals(origin) || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535
                    || Arrays.stream(path.split("/", -1)).anyMatch(part -> part.equals(".") || part.equals(".."))
                    || !path.startsWith("/") || path.length() > 1024 || path.contains("%") || path.contains("\\")
                    || !URI.create(origin + path).normalize().getRawPath().equals(path)
                    || (origin + path).chars().anyMatch(c -> c <= 32 || c >= 127)) throw new IllegalArgumentException("Invalid HTTP endpoint policy");
        }
        public boolean allows(URI uri) {
            if (uri.getHost() == null || uri.getRawPath() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getRawPath().contains("%") || uri.getRawPath().contains("\\") || !uri.normalize().equals(uri)
                    || Arrays.stream(uri.getRawPath().split("/", -1)).anyMatch(part -> part.equals(".") || part.equals(".."))) return false;
            var base = URI.create(origin);
            int expected = base.getPort() < 0 ? base.getScheme().equals("https") ? 443 : 80 : base.getPort();
            int actual = uri.getPort() < 0 ? uri.getScheme().equals("https") ? 443 : 80 : uri.getPort();
            return base.getScheme().equals(uri.getScheme()) && base.getHost().equalsIgnoreCase(uri.getHost()) && expected == actual
                    && (uri.getRawPath().equals(path) || uri.getRawPath().startsWith(path.endsWith("/") ? path : path + "/"));
        }
    }
    public PluginServicePolicy {
        Objects.requireNonNull(trust);
        var copy = new HashMap<String,Set<Endpoint>>();
        http.forEach((plugin, endpoints) -> {
            V2Checks.id(plugin); var values = Set.copyOf(endpoints);
            if (!trust.allowedIds().contains(plugin) || values.size() > 16) throw new IllegalArgumentException("Network policy scope");
            copy.put(plugin, values);
        });
        if (copy.size() > 128) throw new IllegalArgumentException("Network policy budget");
        http = Map.copyOf(copy);
    }
}
