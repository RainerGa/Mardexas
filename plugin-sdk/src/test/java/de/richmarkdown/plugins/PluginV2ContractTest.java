/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginV2ContractTest {
    @Test void datePickerAcceptsEmptyOrValidIsoDatesOnly() {
        assertTrue(PluginApi.supports(2, 4));
        for (String date : java.util.List.of("", "2028-02-29")) {
            assertEquals(date, UiNode.leaf("due", UiNode.Kind.DATE_PICKER, "Date", date).value());
        }
        for (String date : java.util.List.of("2027-02-29", "28.02.2027", "+12000-01-01")) {
            assertThrows(IllegalArgumentException.class, () -> UiNode.leaf("due", UiNode.Kind.DATE_PICKER, "Date", date));
        }
    }

    private static final String METADATA = """
            {"id":"example.tools","version":"1","apiVersion":2,"publisher":"test",
             "entryPoint":"example.Tools","permissions":["document.read"],
             "optionalPermissions":["views","settings"]}
            """;

    private static PluginPackageMetadata parse(String json) throws IOException {
        return PluginPackages.readMetadata(json.getBytes(StandardCharsets.UTF_8));
    }

    @Test void independentV2SurfaceBaselineFreezesRecordPatternsAndEntryPoint() throws Exception {
        try (var input = java.util.Objects.requireNonNull(getClass().getResourceAsStream("/compatibility/api-v2-baseline.txt"));
                var reader = new java.io.BufferedReader(new java.io.InputStreamReader(input, StandardCharsets.UTF_8))) {
            for (String line : reader.lines().filter(value -> !value.isBlank() && !value.startsWith("#")).toList()) {
                String[] parts = line.split("\\|", -1);
                var type = Class.forName(parts[0]);
                assertTrue(type.isRecord());
                assertEquals(parts[1], java.util.Arrays.stream(type.getRecordComponents())
                        .map(component -> component.getType().getTypeName() + " " + component.getName())
                        .collect(java.util.stream.Collectors.joining(",")));
            }
        }
        assertEquals(java.util.concurrent.CompletionStage.class,
                PluginV2.class.getMethod("activate", PluginContextV2.class, HostCapabilities.class).getReturnType());
        assertTrue(java.lang.reflect.Modifier.isAbstract(
                PluginV2.class.getMethod("activate", PluginContextV2.class, HostCapabilities.class).getModifiers()));
        assertTrue(PluginV2.class.getMethod("activate", PluginContext.class).isDefault());
        assertEquals(HostCapabilities.class, PluginContextV2.class.getMethod("capabilities").getReturnType());
    }

    @Test void versionTwoHasIndependentRevisionsAndPreservesLegacyConstants() throws Exception {
        assertEquals(1, PluginApi.VERSION);
        assertEquals(10, PluginApi.REVISION);
        assertEquals(Set.of(1, 2), PluginApi.SUPPORTED_VERSIONS);
        assertTrue(PluginApi.supports(2, 1));
        assertFalse(PluginApi.supports(2, 0));
        assertFalse(PluginApi.supports(2, PluginApi.V2_REVISION + 1));
        assertEquals(2, parse(METADATA).manifest().apiVersion());
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":1")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":3")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"apiVersion\":2", "\"apiVersion\":2,\"minimumApiRevision\":" + (PluginApi.V2_REVISION + 1) + "")));
    }

    @Test void acceptsTaskContractAndReportsUnsupportedRevision() throws IOException {
        String metadata = METADATA.replace("\"apiVersion\":2", "\"apiVersion\":2,\"minimumApiRevision\":3");
        assertEquals(2, parse(metadata).manifest().apiVersion());
        int future = PluginApi.V2_REVISION + 1;
        var failure = assertThrows(PluginPackages.UnsupportedApiException.class,
                () -> parse(metadata.replace("\"minimumApiRevision\":3", "\"minimumApiRevision\":" + future)));
        assertEquals(2, failure.version());
        assertEquals(future, failure.revision());
    }

    @Test void networkDescriptionRequiresSignedRevisionAndNetworkPermission() throws Exception {
        String metadata = """
                {"id":"example.tools","version":"1","apiVersion":2,"minimumApiRevision":7,"publisher":"test",
                "entryPoint":"example.Tools","permissions":["net.http.async"],
                "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/api",
                "parameterLabel":"Service ID","parameterExample":"example-service"}}
                """;
        assertEquals(Set.of("net.http.async"), parse(metadata).manifest().permissions());
        assertThrows(IOException.class, () -> parse(metadata.replace("\"minimumApiRevision\":7", "\"minimumApiRevision\":6")));
        assertThrows(IOException.class, () -> parse(metadata.replace("net.http.async", "commands")));
        assertThrows(IOException.class, () -> parse(metadata.replace("parameterExample", "unknown")));
        assertThrows(IOException.class, () -> parse(metadata.replace("https://example.org/api", "file:///example")));
    }

    @Test void optionalPermissionsNeedBothPolicyAndHostConsent() throws Exception {
        var metadata = parse(METADATA);
        var key = java.security.KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        var policy = new PluginPolicy(Map.of("test", key), Set.of("example.tools"), Set.of(), Set.of("document.read", "views"));
        assertEquals(Set.of("document.read", "views"), metadata.authorize(policy, Set.of("document.read", "views", "settings")).permissions());
        assertEquals(Set.of("document.read"), metadata.authorize(policy, Set.of("document.read")).permissions());
        assertThrows(SecurityException.class, () -> metadata.authorize(policy, Set.of("views")));
        assertEquals(Set.of("document.read"), metadata.manifest().permissions());
        assertEquals(Set.of("views", "settings"), metadata.optionalPermissions());
        assertThrows(UnsupportedOperationException.class, () -> metadata.optionalPermissions().clear());
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"views\",\"views\"")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"document.read\"")));
        assertThrows(IOException.class, () -> parse(METADATA.replace("\"views\",\"settings\"", "\"filesystem.all\"")));
    }

    @Test void v2InheritsAllV1RevisionTenServices() throws Exception {
        assertEquals(Set.of("document.caret.read"), parse(METADATA.replace("\"document.read\"", "\"document.caret.read\"")).manifest().permissions());
        var capabilities = new HostCapabilities(2, 1, Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        assertTrue(capabilities.supports("views"));
        assertFalse(capabilities.supports("settings"));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(1, 1, Set.of(), JsonFrames.MAX_BYTES));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(2, 1, Set.of("unknown"), JsonFrames.MAX_BYTES));
        assertThrows(IllegalArgumentException.class, () -> new HostCapabilities(2, 1, Set.of(), Integer.MAX_VALUE));
    }
}
