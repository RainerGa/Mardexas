/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package perf;

import java.lang.management.ManagementFactory;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Synchronous component measurements. Fixture creation and assertions are outside each sample. */
public final class Probe {
    private static final com.sun.management.ThreadMXBean THREAD =
            (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
    private Probe() {}

    public static <T> void measure(String name, Supplier<T> operation, Consumer<T> check) {
        if (!THREAD.isThreadAllocatedMemoryEnabled() || !THREAD.isThreadCpuTimeEnabled())
            throw new IllegalStateException("Thread counters unavailable");
        int count = Integer.getInteger("perf.samples", 100);
        long[][] values = new long[count][3];
        for (int i = -Integer.getInteger("perf.warmup", 30); i < count; i++) {
            long bytes = THREAD.getCurrentThreadAllocatedBytes();
            long cpu = THREAD.getCurrentThreadCpuTime();
            long start = System.nanoTime();
            T result = operation.get();
            long elapsed = System.nanoTime() - start;
            cpu = THREAD.getCurrentThreadCpuTime() - cpu;
            bytes = THREAD.getCurrentThreadAllocatedBytes() - bytes;
            check.accept(result);
            if (i >= 0) {
                values[i][0] = elapsed;
                values[i][1] = cpu;
                values[i][2] = bytes;
            }
        }
        for (int i = 0; i < count; i++)
            System.out.println(name + "," + i + "," + values[i][0] + "," + values[i][1] + "," + values[i][2]);
    }

    public static void require(boolean valid) {
        if (!valid) throw new AssertionError("Incorrect benchmark output");
    }
}
