/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginPackages;
import java.io.IOException;

/** Host-owned OS isolation provider. The registry never falls back to an ordinary JVM. */
@FunctionalInterface
public interface SandboxLauncher {
    /** Starts verified code with filesystem, network, process and resource restrictions. */
    SandboxProcess launch(PluginPackages.Verified plugin) throws IOException;
}
