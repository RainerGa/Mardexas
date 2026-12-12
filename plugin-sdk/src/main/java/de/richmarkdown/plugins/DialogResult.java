/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Map;
/** Cancellation includes closing the window, timeout and registration revocation. */
public record DialogResult(boolean confirmed, Map<String,String> values) {
    public DialogResult {
        values = Map.copyOf(values);
        V2Checks.values(values);
    }
}
