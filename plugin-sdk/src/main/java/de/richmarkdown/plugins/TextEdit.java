/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.util.Objects;

/** Replacement of a half-open range in exported document coordinates. */
public record TextEdit(int start, int end, String text) {
    /** Creates a replacement with an ordered nonnegative range. */
    public TextEdit {
        Objects.requireNonNull(text);
        if (start < 0 || end < start) throw new IllegalArgumentException("Invalid text range");
        requireUnicode(text);
    }

    static void requireUnicode(String text) {
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (++index >= text.length() || !Character.isLowSurrogate(text.charAt(index))) {
                    throw new IllegalArgumentException("Unpaired surrogate");
                }
            } else if (Character.isLowSurrogate(current)) {
                throw new IllegalArgumentException("Unpaired surrogate");
            }
        }
    }
}
