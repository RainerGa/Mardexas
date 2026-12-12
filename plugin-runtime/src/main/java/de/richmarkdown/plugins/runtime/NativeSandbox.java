/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

/** Trusted native bootstrap. There is deliberately no Java fallback. */
final class NativeSandbox {
    private NativeSandbox() { }
    static native void install();
}
