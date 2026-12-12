/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Literal rule executed by the host after committed input with an empty selection. */
public record InputRule(String pluginId, String trigger, String suffix) {
    /** Bounds the work and generated text of each rule. */
    public InputRule {
        Objects.requireNonNull(pluginId);
        Objects.requireNonNull(trigger);
        Objects.requireNonNull(suffix);
        if (pluginId.isBlank() || trigger.isEmpty() || trigger.length() > 32 || suffix.length() > 256) {
            throw new IllegalArgumentException("Invalid input rule");
        }
        TextEdit.requireUnicode(trigger);
        TextEdit.requireUnicode(suffix);
        if (trigger.indexOf('\ufeff') >= 0 || suffix.indexOf('\ufeff') >= 0) {
            throw new IllegalArgumentException("Input rules cannot contain native block delimiters");
        }
    }
}
