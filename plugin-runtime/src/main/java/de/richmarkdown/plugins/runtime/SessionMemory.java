/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.PluginSessionData;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Host-owned volatile storage. Only the handle survives runner replacement. */
final class SessionMemory {
    private final Map<String, PluginSessionData> entries = new HashMap<>();
    private int used;
    private long revision;
    private boolean closed;

    synchronized PluginSessionData read(String key) {
        if (closed) throw new SecurityException("Session closed");
        return entries.getOrDefault(key, new PluginSessionData(key, 0, ""));
    }

    synchronized PluginSessionData write(PluginSessionData update) {
        var old = read(update.key());
        if (old.revision() != update.revision()) throw new java.util.ConcurrentModificationException();
        int next = used - bytes(old.value()) + bytes(update.value());
        if (next > 8 * 1024 * 1024 || entries.size() >= 256 && old.revision() == 0) {
            throw new IllegalStateException("Session capacity exceeded");
        }
        var result = new PluginSessionData(update.key(), ++revision, update.value());
        entries.put(update.key(), result);
        used = next;
        return result;
    }

    private static int bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    synchronized void close() {
        closed = true;
        entries.clear();
        used = 0;
    }
}
