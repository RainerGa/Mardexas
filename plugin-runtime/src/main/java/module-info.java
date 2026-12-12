/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
/** Trusted package verification, process admission and capability broker. */
module de.richmarkdown.plugins.runtime {
    requires java.net.http;
    requires transitive de.richmarkdown.plugins;
    // Compile-time only: used by PluginCompatibilityTest (javax.tools.ToolProvider) in IDEs/JPMS test builds.
    requires static java.compiler;
    exports de.richmarkdown.plugins.runtime;
}
