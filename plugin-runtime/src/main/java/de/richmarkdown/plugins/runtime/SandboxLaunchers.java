/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Path;

/** Selects a mandatory OS backend; unsupported or incomplete installations fail closed. */
public final class SandboxLaunchers {
    private SandboxLaunchers() { }

    /** Creates the installed Windows or Linux/Flatpak backend without an ordinary-JVM fallback. */
    public static SandboxLauncher fromInstallation(Path workDirectory) throws IOException {
        String os = System.getProperty("os.name");
        if (os.startsWith("Windows")) return WindowsSandboxLauncher.fromInstallation(workDirectory);
        if (os.equals("Linux")) return LinuxSandboxLauncher.fromInstallation(workDirectory);
        throw new IOException("Plugin isolation unavailable on this operating system");
    }
}
