/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginServiceChainTest {
    @Test void limitsChainsBuiltFromEitherEndAndRejectsCyclesWithoutChangingEdges() {
        var forward = new HashMap<String,String>();
        for (int i = 0; i < 4; i++) add(forward, "p" + i, "p" + (i + 1));
        var snapshot = Map.copyOf(forward);
        assertThrows(SecurityException.class, () -> add(forward, "p4", "p5"));
        assertEquals(snapshot, forward);
        assertThrows(SecurityException.class, () -> add(forward, "p4", "p0"));
        assertThrows(SecurityException.class, () -> add(forward, "p0", "other"));
        assertThrows(SecurityException.class, () -> add(forward, "self", "self"));

        var reverse = new HashMap<String,String>();
        for (int i = 4; i > 0; i--) add(reverse, "p" + i, "p" + (i + 1));
        assertThrows(SecurityException.class, () -> add(reverse, "p0", "p1"));
        // Independent callers may share a peer; an unrelated service remains available.
        add(reverse, "sibling", "p2");
        add(reverse, "other", "leaf");
        assertEquals(6, reverse.size());
    }

    @Test void joiningShortChainsCannotCreateAnOverlongCombinedChain() {
        var edges = new HashMap<>(Map.of("a", "b", "b", "c", "d", "e", "e", "f"));
        assertThrows(SecurityException.class, () -> add(edges, "c", "d"));
        edges.remove("e");
        add(edges, "c", "d");
        assertEquals("d", edges.get("c"));
    }

    private static void add(Map<String,String> edges, String caller, String target) {
        PluginRegistry.checkServiceChain(edges, caller, target);
        edges.put(caller, target);
    }
}
