/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

/** Compatibility identifiers for the experimental Java and wire contracts. */
public final class PluginApi {
    /** Incompatible contract changes require a new major version. */
    public static final int VERSION = 1;
    /** Latest additive contract revision; independent of artifact versions. */
    public static final int REVISION = 10;

    /** Supported major contracts; the v1 constants remain frozen. */
    public static final java.util.Set<Integer> SUPPORTED_VERSIONS = java.util.Set.of(1, 2);
    /** Latest revision of the independent v2 contract. */
    public static final int V2_REVISION = 10;

    /** Whether this host can accept the signed package's required contract identifiers. */
    public static boolean supports(int version, int minimumRevision) {
        return minimumRevision >= 1 && ((version == VERSION && minimumRevision <= REVISION)
                || (version == 2 && minimumRevision <= V2_REVISION));
    }

    private PluginApi() { }
}
