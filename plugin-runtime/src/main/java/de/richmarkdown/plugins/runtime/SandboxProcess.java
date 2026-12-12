/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.InputStream;
import java.io.OutputStream;

/** Trusted transport to an OS-isolated process; never implemented by plugin code. */
public interface SandboxProcess extends AutoCloseable {
    /** Receives framed responses. */
    InputStream input();
    /** Sends framed requests. */
    OutputStream output();
    /** Kills the entire process group and releases all transport resources. */
    @Override void close();
}
