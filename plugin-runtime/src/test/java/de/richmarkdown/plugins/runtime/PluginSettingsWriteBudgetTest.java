/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginSettingsWriteBudgetTest {
    @Test void boundsBurstRefillsFractionallyAndCapsIdleCredit() {
        var time = new AtomicLong(Long.MAX_VALUE - 500_000_000L);
        var budget = new PluginSettingsWriteBudget(time::get);
        for (int i = 0; i < 4; i++) budget.acquire();
        assertThrows(RejectedExecutionException.class, budget::acquire);
        time.addAndGet(999_999_999L); // Monotonic nanoTime may wrap across the signed long boundary.
        assertThrows(RejectedExecutionException.class, budget::acquire);
        time.incrementAndGet();
        assertDoesNotThrow(budget::acquire);
        assertThrows(RejectedExecutionException.class, budget::acquire);
        time.addAndGet(60_000_000_000L);
        for (int i = 0; i < 4; i++) budget.acquire();
        assertThrows(RejectedExecutionException.class, budget::acquire);
    }
}
