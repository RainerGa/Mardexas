/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

/** A trusted launcher could not confirm termination. The global process slot must remain reserved. */
public final class SandboxCleanupException extends java.io.IOException {
    private static final long serialVersionUID = 1L;
    /** Reports a failed OS cleanup without exposing plugin-controlled diagnostics. */
    public SandboxCleanupException(String message, Throwable cause) { super(message, cause); }
}
