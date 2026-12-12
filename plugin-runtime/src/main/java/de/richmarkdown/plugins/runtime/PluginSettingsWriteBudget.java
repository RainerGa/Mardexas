/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.util.concurrent.RejectedExecutionException;
import java.util.function.LongSupplier;

/** Fail-fast admission before settings disk I/O; shared by plugin requests and host forms. */
final class PluginSettingsWriteBudget {
    private static final long SECOND = 1_000_000_000L;
    private static final long CAPACITY = 4 * SECOND;
    private final LongSupplier clock;
    private long available = CAPACITY;
    private long updated;

    PluginSettingsWriteBudget() { this(System::nanoTime); }

    PluginSettingsWriteBudget(LongSupplier clock) {
        this.clock = java.util.Objects.requireNonNull(clock);
        updated = clock.getAsLong();
    }

    synchronized void acquire() {
        long now = clock.getAsLong();
        long elapsed = now - updated;
        if (elapsed > 0) {
            available += Math.min(elapsed, CAPACITY - available);
            updated = now;
        }
        if (available < SECOND) throw new RejectedExecutionException("Settings write rate exceeded");
        available -= SECOND;
    }
}
