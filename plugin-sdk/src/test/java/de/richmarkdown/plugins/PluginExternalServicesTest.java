/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.net.URI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginExternalServicesTest {
    @Test void policyLimitsEndpointsToTrustedPluginsAndCopiesTheirRules() {
        var trust = new PluginPolicy(Map.of(), Set.of("test.plugin"), Set.of(), Set.of("net.http"));
        var endpoint = new PluginServicePolicy.Endpoint("https://example.org", "/api");
        var rules = new HashSet<>(Set.of(endpoint));
        var policy = new PluginServicePolicy(trust, Map.of("test.plugin", rules));
        rules.clear();
        assertEquals(Set.of(endpoint), policy.http().get("test.plugin"));
        assertThrows(UnsupportedOperationException.class, () -> policy.http().clear());
        assertThrows(IllegalArgumentException.class, () -> new PluginServicePolicy(trust, Map.of("other.plugin", rules)));
        for (int i = 0; i < 17; i++) rules.add(new PluginServicePolicy.Endpoint("https://example.org", "/api/" + i));
        assertThrows(IllegalArgumentException.class, () -> new PluginServicePolicy(trust, Map.of("test.plugin", rules)));
        assertTrue(endpoint.allows(URI.create("https://EXAMPLE.org:443/api")));
        assertTrue(new PluginServicePolicy.Endpoint("http://example.org:80", "/").allows(URI.create("http://example.org/a")));
        for (String suffix : List.of("/api#fragment", "/api/%2e", "/api/./x", "/api//x")) {
            assertFalse(endpoint.allows(URI.create("https://example.org" + suffix)));
        }
        assertFalse(endpoint.allows(URI.create("https://user@example.org/api")));
        for (String origin : List.of("https://example.org/", "https://example.org:0", "https://example.org?q=x")) {
            assertThrows(IllegalArgumentException.class, () -> new PluginServicePolicy.Endpoint(origin, "/api"));
        }
    }

    @Test void asynchronousHttpResultsRequireExactlyOneOutcomeAndCanonicalRequestBytes() {
        var request = new PluginExternalServices.AsyncHttpRequest("doc", "req", "AQ==");
        var configured = new PluginExternalServices.ConfiguredHttpRequest(request, "generation");
        assertEquals("generation", configured.generation());
        assertEquals("req", new PluginExternalServices.HttpCancellation("doc", "req").requestId());
        assertEquals("", new PluginExternalServices.HttpConfiguration("", "").generation());
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpConfiguration("", "bad id"));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.AsyncHttpRequest("doc", "req", "AQ"));
        var headers = new HashMap<>(Map.of("type", "json"));
        var response = new PluginExternalServices.HttpResult(200, headers, "AQ==");
        headers.clear();
        assertEquals("json", response.headers().get("type"));
        assertEquals(response, new PluginExternalServices.AsyncHttpResult("doc", "req", response, "").response());
        assertEquals("timeout", new PluginExternalServices.AsyncHttpResult("doc", "req", null, "timeout").error());
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.AsyncHttpResult("doc", "req", null, ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.AsyncHttpResult("doc", "req", response, "error"));
        for (int status : List.of(99, 600)) {
            assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpResult(status, Map.of(), ""));
        }
        String oversized = Base64.getEncoder().encodeToString(new byte[65537]);
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpResult(200, Map.of(), oversized));
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.AsyncHttpRequest("doc", "req", oversized));
        assertEquals("AQ==", new PluginExternalServices.HttpRequest("doc", "https://example.org", "POST", "application/json", "AQ==").data());
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.HttpRequest("doc", "https://example.org", "HEAD", "text/plain", ""));
    }

    @Test void serviceRegistrationsAndBrokerAttributionUseImmutableBoundedPayloads() {
        var services = new HashSet<>(Set.of("lookup"));
        var registration = new PluginExternalServices.Registration("doc", services);
        services.clear();
        assertEquals(Set.of("lookup"), registration.services());
        for (int i = 0; i < 17; i++) services.add("service" + i);
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.Registration("doc", services));
        var values = new HashMap<>(Map.of("key", "value"));
        var call = new PluginExternalServices.Call("doc", "target", "lookup", values);
        var invocation = new PluginExternalServices.Invocation("doc", "caller", "lookup", values);
        var reply = new PluginExternalServices.Reply(values);
        values.clear();
        assertEquals("caller", invocation.callerPluginId());
        assertEquals("target", call.pluginId());
        assertEquals(Map.of("key", "value"), call.values());
        assertEquals(call.values(), invocation.values());
        assertEquals(call.values(), reply.values());
        assertThrows(IllegalArgumentException.class, () -> new PluginExternalServices.Call("doc", "target", "lookup", Map.of("key", "x".repeat(16384))));
    }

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
    @Test void richRenderingPreservesTableCellsAndRestrictsMultilineContentToCode() {
        var request = new PluginRenderersV2.Request("doc", 1, "provider", PluginRenderers.Kind.MARKDOWN, "text");
        assertEquals("markdown.render.v2", request.requiredPermission());
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Request("doc", 1, "provider", PluginRenderers.Kind.PRINT, "text"));
        var root = UiNode.leaf("label", UiNode.Kind.LABEL, "Title", "");
        assertEquals(root, new PluginRenderersV2.Preview("doc", 1, "preview", "Title", root).root());
        var run = new PluginRenderersV2.Run("Label", false, false, false, false, false, "mailto:example@example.org");
        var cell = List.of(run);
        var rows = List.of(List.of(cell, cell), List.of(cell, cell));
        var table = new PluginRenderersV2.Block(PluginRenderersV2.Kind.TABLE, 0, 1, false, "", "", List.of(), rows);
        assertEquals(rows, new PluginRenderersV2.Result(true, List.of(table)).blocks().getFirst().rows());
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.TABLE,
                0, 1, false, "", "", List.of(), List.of(List.of(cell), List.of(cell, cell))));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.TABLE,
                0, 1, false, "", "", cell, rows));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.HEADING,
                7, 1, false, "", "", cell, List.of()));
        var multiline = new PluginRenderersV2.Run("one\ntwo", false, false, false, false, true, "");
        assertEquals(List.of(multiline), new PluginRenderersV2.Block(PluginRenderersV2.Kind.CODE,
                0, 1, false, "java", "", List.of(multiline), List.of()).runs());
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.PARAGRAPH,
                0, 1, false, "", "", List.of(multiline), List.of()));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Block(PluginRenderersV2.Kind.TABLE,
                0, 1, false, "", "", List.of(), List.of(List.of(List.of(multiline)))));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Run("bad\r", false, false, false, false, false, ""));
        assertThrows(IllegalArgumentException.class, () -> new PluginRenderersV2.Run("label", false, false, false,
                false, false, "https://user@example.org"));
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
