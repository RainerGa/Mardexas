/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginV2AdmissionTest {
    @TempDir Path temporary;

    private static final String NETWORK_METADATA = """
            {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":7,
             "publisher":"test","entryPoint":"example.Tools","permissions":["net.http.async"],
             "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/v1/chat/completions",
             "parameterLabel":"Service ID","parameterExample":"example-service"}}
            """;

    private PluginRegistry networkRegistry(PluginServicePolicy.Endpoint endpoint) throws Exception {
        var fixture = new TestPackages(Set.of("commands"));
        var policy = new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), Set.of("net.http.async"));
        var services = policy.withExternalServices(Map.of("test.plugin", Set.of(endpoint)));
        var store = new PluginStore(temporary.resolve("store"));
        var archive = fixture.archive(NETWORK_METADATA.getBytes(StandardCharsets.UTF_8));
        store.install(archive, "test.plugin", policy);
        return new PluginRegistry(store, services, SandboxLaunchers.fromInstallation(temporary.resolve("runtime")),
                event -> { }, Duration.ofSeconds(2));
    }

    @Test @EnabledOnOs(OS.LINUX)
    void namedNetworkProfilesRetainCredentialsOnlyForTheApprovedEndpoint() throws Exception {
        String id = "test.plugin";
        String url = "https://example.org/api";
        var endpoint = new PluginServicePolicy.Endpoint("https://example.org", "/api");
        try (var registry = networkRegistry(endpoint)) {
            assertTrue(registry.networkManaged());
            assertEquals(Set.of(endpoint), registry.configuredNetworkEndpoints(id));
            assertEquals("Service ID", registry.networkDescription(id).parameterLabel());
            assertThrows(SecurityException.class, () -> registry.networkDescription("missing.plugin"));
            assertThrows(IllegalStateException.class, () -> registry.networkProfiles("missing.plugin"));
            assertThrows(IllegalStateException.class, () -> registry.configureNamedNetworkProfile(
                    "missing.plugin", null, "Default", url, "", false, "model"));
            assertThrows(IllegalStateException.class, () -> registry.activateNetworkProfile("missing.plugin", "Default"));
            assertThrows(IllegalStateException.class, () -> registry.removeNetworkProfile("missing.plugin", "Default"));
            assertTrue(registry.httpEndpointConfiguration("missing.plugin").isEmpty());
            assertEquals(Map.of(), registry.networkProfiles(id));
            assertThrows(IllegalArgumentException.class, () -> registry.configureNamedNetworkProfile(id, null, " ", url, "", false, "model"));
            assertThrows(IllegalArgumentException.class, () -> registry.configureNamedNetworkProfile(id, null, "name", url, "", false, ""));
            assertThrows(IllegalArgumentException.class, () -> registry.configureNamedNetworkProfile(id, null, "name", url, "", false, "bad\nname"));
            assertThrows(SecurityException.class, () -> registry.configureNamedNetworkProfile(id, null, "name", url + "2", "", false, "model"));
            assertThrows(IllegalStateException.class, () -> registry.configureNamedNetworkProfile(id, "missing", "name", url, "", false, "model"));
            assertThrows(IllegalStateException.class, () -> registry.configureNamedNetworkProfile(id, null, "name", url, "", true, "model"));
            registry.configureNamedNetworkProfile(id, null, " Default ", url, "secret", false, "first");
            assertThrows(IllegalArgumentException.class, () -> registry.configureNamedNetworkProfile(id, null, "Default", url, "", false, "model"));
            assertThrows(IllegalStateException.class, () -> registry.configureNamedNetworkProfile(id, "Default", "Default", url + "/new", "", true, "model"));
            assertThrows(IllegalStateException.class, () -> registry.configureNamedNetworkProfile(id, "Default", "Default", url, "new", true, "model"));
            registry.configureHttpEndpoint(id, url + "/new", "", false, "second");
            assertEquals(Set.of("Default", "Default 2"), registry.networkProfiles(id).keySet());
            registry.configureNamedNetworkProfile(id, "Default", "Renamed", url, "", true, "updated");
            var profiles = registry.networkProfiles(id);
            assertEquals(Set.of("Renamed", "Default 2"), profiles.keySet());
            assertEquals(new PluginRegistry.HttpEndpointConfiguration(url, true, "updated"), profiles.get("Renamed"));
            assertThrows(UnsupportedOperationException.class, profiles::clear);
            assertThrows(IllegalArgumentException.class, () -> registry.activateNetworkProfile(id, "missing"));
            registry.activateNetworkProfile(id, "Default 2");
            assertEquals(profiles.get("Default 2"), registry.httpEndpointConfiguration(id).orElseThrow());
            registry.removeNetworkProfile(id, "Default 2");
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
            assertEquals(Set.of("Renamed"), registry.networkProfiles(id).keySet());
            registry.activateNetworkProfile(id, "Renamed");
            registry.clearHttpEndpoint(id);
            assertTrue(registry.networkProfiles(id).isEmpty());
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void networkDiscoveryRestrictsBothUrlsBeforeSendingCredentials() throws Exception {
        String id = "test.plugin";
        String url = "https://example.org/v1/chat/completions";
        var endpoint = new PluginServicePolicy.Endpoint("https://example.org", "/v1/chat");
        try (var registry = networkRegistry(endpoint)) {
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, url + "?x=y", ""));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, url, "bad token"));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, url, "x".repeat(4097)));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, url, "", false, "x".repeat(257)));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, "http://example.org/api", ""));
            assertThrows(SecurityException.class, () -> registry.configureHttpEndpoint(id, "http://10.0.0.1/api", ""));
            assertThrows(SecurityException.class, () -> registry.configureHttpEndpoint(id, "http://172.16.0.1/api", ""));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, "http://172.15.0.1/api", ""));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint(id, "http://10.0.0.1/api", "token"));
            assertDiscoveryFailure(registry, url, false, SecurityException.class);
            assertDiscoveryFailure(registry, url, true, IllegalStateException.class);
            assertDiscoveryFailure(registry, "https://example.org/v1/chat", false, IllegalArgumentException.class);
        }
    }

    private static void assertDiscoveryFailure(PluginRegistry registry, String url, boolean retain, Class<? extends Exception> type) {
        var failure = assertThrows(ExecutionException.class, () -> registry.discoverNetworkParameters("test.plugin", null,
                url, "secret", retain).toCompletableFuture().get(4, TimeUnit.SECONDS));
        assertInstanceOf(type, failure.getCause());
    }

    @Test @EnabledOnOs(OS.LINUX)
    void modelDiscoveryUsesTheCompanionEndpointAndReturnsOnlySortedDistinctValidIds() throws Exception {
        try (var socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"));
                var registry = networkRegistry(new PluginServicePolicy.Endpoint("http://127.0.0.1:" + socket.getLocalPort(), "/v1"));
                var worker = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            socket.setSoTimeout(4000);
            String url = "http://127.0.0.1:" + socket.getLocalPort() + "/v1/chat/completions";
            registry.configureNamedNetworkProfile("test.plugin", null, "Local", url, "test-token", false, "first");
            var serving = worker.submit(() -> {
                try (var client = socket.accept()) {
                    client.setSoTimeout(3000);
                    var input = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    assertEquals("GET /v1/models HTTP/1.1", input.readLine());
                    var headers = new java.util.ArrayList<String>();
                    for (String line; (line = input.readLine()) != null && !line.isEmpty();) headers.add(line);
                    assertTrue(headers.contains("Authorization: Bearer test-token"));
                    byte[] data = """
                            {"data":[{"id":"z"},{"id":"a"},{"id":"a"},{"id":" "},{"id":"bad\\nmodel"}]}
                            """.getBytes(StandardCharsets.UTF_8);
                    client.getOutputStream().write(("HTTP/1.1 200 OK\r\nContent-Length: " + data.length
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    client.getOutputStream().write(data);
                }
                return null;
            });
            var result = registry.discoverNetworkParameters("test.plugin", "Local", url, "", true).toCompletableFuture();
            serving.get(5, TimeUnit.SECONDS);
            assertEquals(List.of("a", "z"), result.get(5, TimeUnit.SECONDS));
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void inaccessibleDesktopTrustRevokesConfiguredEndpointsAndBlocksConfigurationChanges() throws Exception {
        String id = "test.plugin";
        String url = "https://example.org/api";
        var fixture = new TestPackages(Set.of("commands"));
        var archive = fixture.archive(NETWORK_METADATA.getBytes(StandardCharsets.UTF_8));
        var store = new PluginStore(temporary.resolve("packages"));
        var unavailable = new java.util.concurrent.atomic.AtomicBoolean();
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), () -> {
            if (unavailable.get()) throw new java.io.IOException("Policy unavailable");
            return null;
        });
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("runtime"));
        try (var registry = new PluginRegistry(store, trust, launcher, event -> { }, Duration.ofSeconds(2))) {
            registry.installApproved(archive, id, fixture.key.getPublic(), Set.of(), false)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            registry.configureHttpEndpoint(id, url, "secret", false, "original");
            unavailable.set(true);
            var failure = assertThrows(SecurityException.class,
                    () -> registry.configureHttpEndpoint(id, url, "", false, "changed"));
            assertInstanceOf(java.io.IOException.class, failure.getCause());
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
            assertThrows(IllegalStateException.class, () -> registry.clearHttpEndpoint(id));
            unavailable.set(false);
            registry.refreshDesktopTrust();
            assertEquals(new PluginRegistry.HttpEndpointConfiguration(url, true, "original"),
                    registry.httpEndpointConfiguration(id).orElseThrow());
            registry.clearHttpEndpoint(id);
            registry.refreshDesktopTrust();
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void registryPersistsConsentChangesAndRevokesProfilesWhenUninstalled() throws Exception {
        String id = "test.plugin";
        var fixture = new TestPackages(Set.of("commands"));
        var archive = fixture.archive(NETWORK_METADATA.replace("\"permissions\"", "\"optionalPermissions\":[\"views\"],\"permissions\"")
                .getBytes(StandardCharsets.UTF_8));
        var store = new PluginStore(temporary.resolve("packages"));
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), () -> null);
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("runtime"));
        try (var registry = new PluginRegistry(store, trust, launcher, event -> { }, Duration.ofSeconds(2))) {
            assertFalse(registry.networkManaged());
            assertTrue(registry.configuredNetworkEndpoints(id).isEmpty());
            assertThrows(ExecutionException.class, () -> registry.installApproved(archive, "other.plugin", fixture.key.getPublic(),
                    Set.of(), false).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertTrue(store.installedIds().isEmpty());
            registry.installApproved(archive, id, fixture.key.getPublic(), Set.of(), false).toCompletableFuture().get(4, TimeUnit.SECONDS);
            var before = trust.load();
            registry.changePermissions(id, before, Set.of("views")).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(Set.of("net.http.async", "views"), trust.load().policy(id).permissions());
            assertThrows(SecurityException.class, () -> registry.changePermissions(id, before, Set.of()));
            registry.configureHttpEndpoint(id, "https://example.org/api", "secret", false, "model");
            assertTrue(registry.httpEndpointConfiguration(id).isPresent());
            registry.uninstall(id).toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertTrue(store.installedIds().isEmpty());
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
            registry.install(archive, id).toCompletableFuture().get(4, TimeUnit.SECONDS);
            registry.refreshDesktopTrust();
            assertTrue(registry.httpEndpointConfiguration(id).isEmpty());
            assertTrue(registry.networkProfiles(id).isEmpty());
        }
    }

    @Test @EnabledOnOs(OS.LINUX)
    void rejectedInstallationRestoresPreviousApprovalAndPreservesExistingPackage() throws Exception {
        String id = "test.plugin";
        var fixture = new TestPackages(Set.of("commands"));
        var archive = fixture.archive(NETWORK_METADATA.getBytes(StandardCharsets.UTF_8));
        var directory = temporary.resolve("packages");
        var store = new PluginStore(directory);
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), () -> null);
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("runtime"));
        try (var registry = new PluginRegistry(store, trust, launcher, event -> { }, Duration.ofSeconds(2))) {
            var before = trust.load();
            var destination = Files.createDirectory(directory.resolve(id + ".mpx"));
            var failure = assertThrows(ExecutionException.class, () -> registry.installApproved(archive, id,
                    fixture.key.getPublic(), Set.of(), false).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertInstanceOf(java.io.IOException.class, failure.getCause());
            assertTrue(Files.isDirectory(destination));
            assertEquals(before, trust.load());
            Files.delete(destination);
            registry.installApproved(archive, id, fixture.key.getPublic(), Set.of(), false)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            var installed = trust.load();
            assertEquals(id, store.load(id, installed).manifest().id());
            var other = new TestPackages(Set.of("commands"));
            var modified = other.archive(NETWORK_METADATA.getBytes(StandardCharsets.UTF_8));
            var denied = assertThrows(ExecutionException.class, () -> registry.installGitHub(modified, id)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertInstanceOf(SecurityException.class, denied.getCause());
            assertEquals(installed, trust.load());
            assertArrayEquals(archive, Files.readAllBytes(destination));
        }
    }

    @Test void signedOptionalGrantsSurviveStorageAndReachTheHandshakeOnlyAfterConsent() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "views", "settings"));
        byte[] metadata = """
                {"id":"test.plugin","version":"2","apiVersion":2,"publisher":"test",
                 "entryPoint":"example.Tools","permissions":["document.read"],
                 "optionalPermissions":["views","settings"]}
                """.getBytes(StandardCharsets.UTF_8);
        var store = new PluginStore(temporary.resolve("store"));
        var archive = temporary.resolve("v2.mpx");
        Files.write(archive, fixture.archive(metadata));
        store.install(archive, fixture.policy);
        assertEquals(Set.of("views", "settings"), store.loadPackage("test.plugin", fixture.policy).metadata().optionalPermissions());
        var sent = new ByteArrayOutputStream();
        var launches = new java.util.concurrent.atomic.AtomicInteger();
        var closes = new java.util.concurrent.atomic.AtomicInteger();
        var replies = new ByteArrayOutputStream();
        JsonFrames.write(replies, PluginWire.response(1, new PluginContributions(java.util.List.of())));
        try (var registry = new PluginRegistry(store, fixture.policy, verified -> {
            launches.incrementAndGet();
            assertEquals(Set.of("document.read", "views"), verified.manifest().permissions());
            return new SandboxProcess() {
                private final ByteArrayInputStream input = new ByteArrayInputStream(replies.toByteArray());
                @Override public java.io.InputStream input() { return input; }
                @Override public java.io.OutputStream output() { return sent; }
                private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();
                @Override public void close() { if (closed.compareAndSet(false, true)) closes.incrementAndGet(); }
            };
        }, event -> { }, Duration.ofSeconds(2))) {
            var handle = registry.start("test.plugin", Set.of("doc"), denied(), () -> { }, Set.of("document.read", "views"))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            var frame = JsonFrames.read(new ByteArrayInputStream(sent.toByteArray())).getAsJsonObject();
            assertEquals("activate", frame.get("method").getAsString());
            assertEquals(handle.capabilities(), PluginWire.capabilities(frame.get("argument")));
            assertEquals(Set.of("document.read", "views"), handle.capabilities().permissions());
            assertFalse(handle.capabilities().supports("settings"));
            var contributions = handle.contributions();
            handle.restart().toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals(2, launches.get());
            assertEquals(1, closes.get());
            assertSame(contributions, handle.contributions());
            assertFalse(handle.isStopped());
            // Removing an optional grant revokes the existing effective session too.
            registry.updatePolicy(new PluginPolicy(fixture.policy.publishers(), Set.of("test.plugin"), Set.of(), Set.of("document.read")));
            assertTrue(handle.isStopped());
        }
    }

    @Test void malformedHandshakeIsRejectedByTheExactWireParser() {
        var valid = PluginWire.JSON.toJsonTree(new HostCapabilities(2, 1, Set.of("views"), ChunkedJsonFrames.MAX_MESSAGE_BYTES)).getAsJsonObject();
        var extra = valid.deepCopy(); extra.addProperty("untrusted", true);
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(extra));
        var type = valid.deepCopy(); type.addProperty("maxMessageBytes", "4194304");
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(type));
        var duplicate = valid.deepCopy(); duplicate.getAsJsonArray("permissions").add("views");
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(duplicate));
        var unsupported = valid.deepCopy();
        unsupported.addProperty("apiVersion", 1);
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(unsupported));
        var malformed = valid.deepCopy();
        malformed.addProperty("permissions", "views");
        assertThrows(java.io.IOException.class, () -> PluginWire.capabilities(malformed));
    }

    private static PluginContext denied() {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
    }
}
