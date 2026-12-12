/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginExternalServicesTest {
    @Test void exactOriginsAndPathBoundariesRejectAmbiguousUrls() {
        var rule = new PluginServicePolicy.Endpoint("https://example.org", "/api");
        assertTrue(rule.allows(URI.create("https://example.org/api/items?q=x")));
        assertFalse(rule.allows(URI.create("https://example.org/apievil")));
        assertFalse(rule.allows(URI.create("https://example.org.evil/api")));
        assertFalse(rule.allows(URI.create("http://example.org/api")));
        assertFalse(rule.allows(URI.create("https://example.org:444/api")));
        assertFalse(new PluginServicePolicy.Endpoint("https://example.org", "/").allows(URI.create("https://example.org/../private")));
        assertThrows(IllegalArgumentException.class, () -> new PluginServicePolicy.Endpoint("https://example.org", "/../private"));
        for (String url : List.of("file:///tmp/x", "https://example.org/../private", "https://example.org:65536/api", "https://user:password@example.org/api", "https://example.org/api/../private", "https://example.org/api/%2e%2e/private", "https://example.org/api#fragment"))
            assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpRequest("doc", url, "GET", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpRequest("doc", "https://example.org/api", "CONNECT", "", ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpRequest("doc", "https://example.org/api", "GET", "", "AQ=="));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.Reply(Map.of("key", "x".repeat(16384))));
    }
    @Test void richBlocksHaveAggregateBudgetsAndLiteralLinkRules() {
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Run("label", false, false, false, false, false, "javascript:alert(1)"));
        var run = new PluginRenderersV2.Run("界😀".repeat(10000), true, false, false, true, false, "https://example.org");
        var block = new PluginRenderersV2.Block(PluginRenderersV2.Kind.PARAGRAPH, 0, 1, false, "", "", List.of(run), List.of());
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Result(true, Collections.nCopies(10, block)));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Result(false, List.of(block)));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.FOOTNOTE, 0, 1, false, "", "", List.of(), List.of()));
    }
}
