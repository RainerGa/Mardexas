/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.time.Instant;

/** Receives structural events only; document contents and plugin messages are never included. */
@FunctionalInterface
public interface PluginAudit {
    /** Records an event in the host's protected audit destination. Implementations must not block. */
    void record(Event event);

    /** Closed vocabulary prevents plugin-controlled text from entering the host audit log. */
    enum Kind { INSTALLED, STARTED, STOPPED, DENIED, FAILED, TIMED_OUT, REVOKED }

    /** Timestamp, verified identity and structural outcome. */
    record Event(Instant time, String pluginId, Kind kind) { }
}
