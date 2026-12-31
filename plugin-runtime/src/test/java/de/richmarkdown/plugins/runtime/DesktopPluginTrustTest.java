/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSnapshot;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginContext;
import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.plugins.PluginPolicy;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DesktopPluginTrustTest {
    @TempDir Path temporary;

    @Test void githubBlockPreservesLocalInstallationAndApproval() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "views", "settings"));
        var archive = fixture.archive(metadata("test.plugin", "document.read", "views", "settings"));
        var source = new java.util.concurrent.atomic.AtomicReference<PluginPolicyFiles.DesktopPolicy>();
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), source::get);
        var store = new PluginStore(temporary.resolve("packages"));
        try (var registry = new PluginRegistry(store, trust, _ -> { throw new AssertionError(); },
                _ -> { }, Duration.ofSeconds(2))) {
            source.set(PluginPolicyFiles.parseDesktop("{\"allowGitHub\":false}".getBytes(StandardCharsets.UTF_8)));
            assertThrows(SecurityException.class, () -> new GitHubCatalog(registry).list());
            assertThrows(ExecutionException.class, () -> registry.installApproved(archive, "test.plugin",
                    fixture.key.getPublic(), Set.of(), true).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertTrue(trust.load().grantedIds().isEmpty());
            registry.installApproved(archive, "test.plugin", fixture.key.getPublic(), Set.of(), false)
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertEquals("test.plugin", store.load("test.plugin", trust.load()).manifest().id());
        }
    }

    @Test void persistsIndependentPublisherAndPermissionGrantsPerPlugin() throws Exception {
        var first = new TestPackages(Set.of("document.read", "views", "settings"));
        var second = new TestPackages(Set.of("document.edit"));
        var trust = new DesktopPluginTrust(temporary, () -> null);
        var initial = trust.load();
        assertFalse(initial.managed());
        assertTrue(initial.allowsInstallation());
        assertTrue(initial.grantedIds().isEmpty());
        byte[] firstArchive = first.archive(metadata("test.plugin", "document.read", "views", "settings"));
        byte[] secondArchive = second.archive(metadata("test.other", "document.edit", "views", "commands"));
        trust.approve(firstArchive, first.key.getPublic(), Set.of("views"));
        var otherWindow = new DesktopPluginTrust(temporary, () -> null);
        var snapshot = otherWindow.approve(secondArchive, second.key.getPublic(), Set.of());
        assertEquals(snapshot, trust.load());
        assertEquals(Set.of("test.plugin", "test.other"), snapshot.grantedIds());
        assertEquals(Set.of("document.read", "views"), snapshot.policy("test.plugin").permissions());
        assertEquals(Set.of("document.edit"), snapshot.policy("test.other").permissions());
        assertEquals(first.key.getPublic(), snapshot.policy("test.plugin").publishers().get("test"));
        assertEquals(second.key.getPublic(), snapshot.policy("test.other").publishers().get("test"));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(firstArchive, snapshot.policy("test.other")));
        byte[] expanded = first.archive(metadata("test.plugin", "document.edit", "views", "settings"));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(expanded, snapshot.policy("test.plugin")));
        byte[] wrongKey = first.archive(metadata("test.other", "document.edit", "views", "commands"));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(wrongKey, snapshot.policy("test.other")));
        byte[] replacement = first.archive(metadata("test.plugin", "document.read", "views", "commands"));
        // Same publisher and allowed required permissions, but different signed bytes require new consent.
        assertDoesNotThrow(() -> PluginPackages.verify(replacement, snapshot.policy("test.plugin")));
        assertThrows(SecurityException.class, () -> snapshot.requireArchive("test.plugin", replacement));
        var unknown = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        assertThrows(SecurityException.class, () -> trust.approve(firstArchive, unknown.getPublic(), Set.of()));
        assertThrows(SecurityException.class, () -> trust.approve(firstArchive, first.key.getPublic(), Set.of("document.edit")));
        var store = new PluginStore(temporary.resolve("store"));
        store.install(firstArchive, "test.plugin", snapshot.policy("test.plugin"));
        assertEquals("test.plugin", store.loadPackage("test.plugin", snapshot).plugin().manifest().id());
        store.changePermissions("test.plugin", trust, snapshot, Set.of("settings"));
        var changed = trust.load();
        assertEquals(Set.of("document.read", "settings"), changed.policy("test.plugin").permissions());
        assertThrows(SecurityException.class, () -> store.changePermissions("test.plugin", trust, snapshot, Set.of()));
        assertThrows(SecurityException.class, () -> store.changePermissions("test.plugin", trust, changed, Set.of("commands")));
        store.changePermissions("test.plugin", trust, changed, Set.of());
        assertEquals(Set.of("document.read"), trust.load().policy("test.plugin").permissions());
        var updated = trust.approve(replacement, first.key.getPublic(), Set.of("views"));
        assertThrows(SecurityException.class, () -> store.loadPackage("test.plugin", updated));
        assertEquals(Set.of("test.other"), trust.revoke("test.plugin").grantedIds());
    }

    @Test void managedPolicySupersedesLocalTrustAndInvalidCentralSourceCannotFallback() throws Exception {
        var fixture = new TestPackages(Set.of("commands"));
        var source = new AtomicReference<PluginPolicyFiles.DesktopPolicy>();
        var broken = new AtomicBoolean();
        var trust = new DesktopPluginTrust(temporary, () -> {
            if (broken.get()) throw new IOException("Invalid central policy");
            return source.get();
        });
        byte[] archive = fixture.archive();
        trust.approve(archive, fixture.key.getPublic(), Set.of());
        var deny = new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of()).withExternalServices(Map.of());
        source.set(new PluginPolicyFiles.DesktopPolicy(deny, true));
        var snapshot = trust.load();
        assertTrue(snapshot.managed());
        assertFalse(snapshot.allowsInstallation());
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive, snapshot.policy("test.plugin")));
        assertThrows(SecurityException.class, () -> trust.revoke("test.plugin"));
        assertThrows(SecurityException.class, () -> trust.approve(archive, fixture.key.getPublic(), Set.of()));
        source.set(new PluginPolicyFiles.DesktopPolicy(fixture.policy.withExternalServices(Map.of()), true));
        assertTrue(trust.load().allowsInstallation());
        broken.set(true);
        assertThrows(IOException.class, trust::load);
        broken.set(false);
        source.set(null);
        assertFalse(trust.load().managed());
        assertEquals(Set.of("test.plugin"), trust.load().grantedIds());
    }

    @Test void personalNetworkApprovalCannotOverrideCentralEndpointPolicy() throws Exception {
        var fixture = new TestPackages(Set.of("commands"));
        var central = new PluginPolicy(Map.of("test", fixture.key.getPublic()), Set.of("test.plugin"),
                Set.of(), Set.of("net.http.async"));
        var source = new AtomicReference<PluginPolicyFiles.DesktopPolicy>();
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), source::get);
        byte[] archive = fixture.archive("""
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":5,
                 "publisher":"test","entryPoint":"example.Tools","permissions":["net.http.async"]}
                """.getBytes(StandardCharsets.UTF_8));
        trust.approve(archive, fixture.key.getPublic(), Set.of());
        var store = new PluginStore(temporary.resolve("packages"));
        store.install(archive, "test.plugin", trust.load().policy("test.plugin"));
        try (var registry = new PluginRegistry(store, trust,
                _ -> { throw new AssertionError("No plugin should start"); }, _ -> { }, Duration.ofSeconds(2))) {
            String endpoint = "https://example.org/api";
            assertTrue(registry.httpEndpointConfiguration("test.plugin").isEmpty());
            registry.configureHttpEndpoint("test.plugin", endpoint, "test-secret");
            try (var reopened = new PluginRegistry(new PluginStore(temporary.resolve("packages")), trust,
                    _ -> { throw new AssertionError("No plugin should start"); }, _ -> { }, Duration.ofSeconds(2))) {
                assertEquals(new PluginRegistry.HttpEndpointConfiguration(endpoint, true),
                        reopened.httpEndpointConfiguration("test.plugin").orElseThrow());
            }
            assertEquals(new PluginRegistry.HttpEndpointConfiguration(endpoint, true),
                    registry.httpEndpointConfiguration("test.plugin").orElseThrow());
            registry.configureHttpEndpoint("test.plugin", endpoint, "", true);
            assertTrue(registry.httpEndpointConfiguration("test.plugin").orElseThrow().credentialConfigured());
            assertThrows(IllegalStateException.class, () -> registry.configureHttpEndpoint(
                    "test.plugin", "https://other.example.org/api", "", true));
            assertEquals(endpoint, registry.httpEndpointConfiguration("test.plugin").orElseThrow().url());
            registry.configureHttpEndpoint("test.plugin", endpoint, "");
            assertFalse(registry.httpEndpointConfiguration("test.plugin").orElseThrow().credentialConfigured());
            registry.clearHttpEndpoint("test.plugin");
            assertTrue(registry.httpEndpointConfiguration("test.plugin").isEmpty());
            assertThrows(IllegalArgumentException.class,
                    () -> registry.configureHttpEndpoint("test.plugin", "http://example.org/api", ""));
            assertDoesNotThrow(() -> registry.configureHttpEndpoint("test.plugin", "http://192.168.10.10:1234/v1/completions", ""));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint("test.plugin", "http://192.168.10.10/api", "secret"));
            assertThrows(IllegalArgumentException.class, () -> registry.configureHttpEndpoint("test.plugin", "http://172.32.0.1/api", ""));
            var approved = new de.richmarkdown.plugins.PluginServicePolicy.Endpoint("http://192.168.10.10:1234", "/v1/completions");
            source.set(new PluginPolicyFiles.DesktopPolicy(central.withExternalServices(Map.of("test.plugin", Set.of(approved))), true));
            assertEquals(Set.of(approved), registry.refreshDesktopTrust().httpEndpoints("test.plugin"));
            assertEquals(approved.origin() + approved.path(), registry.httpEndpointConfiguration("test.plugin").orElseThrow().url());
            String allowedUrl = approved.origin() + approved.path();
            registry.configureHttpEndpoint("test.plugin", allowedUrl, "");
            assertEquals(allowedUrl, registry.httpEndpointConfiguration("test.plugin").orElseThrow().url());
            source.set(new PluginPolicyFiles.DesktopPolicy(central.withExternalServices(Map.of()), true));
            assertThrows(SecurityException.class, () -> registry.configureHttpEndpoint("test.plugin", "http://192.168.10.10/api", ""));
            assertTrue(registry.httpEndpointConfiguration("test.plugin").isEmpty());
            assertThrows(SecurityException.class, () -> registry.configureHttpEndpoint("test.plugin", endpoint, ""));
            source.set(null);
            assertDoesNotThrow(() -> registry.configureHttpEndpoint("test.plugin", endpoint, ""));
            trust.revoke("test.plugin");
            assertThrows(SecurityException.class, () -> registry.configureHttpEndpoint("test.plugin", endpoint, ""));
        }
    }

    @Test void signedServiceParameterPersistsAndResetIsSharedAcrossRegistries() throws Exception {
        var fixture = new TestPackages(Set.of("commands"));
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), () -> null);
        byte[] archive = fixture.archive("""
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":7,
                 "publisher":"test","entryPoint":"example.Tools","permissions":["net.http.async"],
                 "networkConfiguration":{"title":"Service settings","endpointExample":"https://example.org/api",
                 "parameterLabel":"Service ID","parameterExample":"example-service"}}
                """.getBytes(StandardCharsets.UTF_8));
        trust.approve(archive, fixture.key.getPublic(), Set.of());
        var directory = temporary.resolve("packages");
        var store = new PluginStore(directory);
        store.install(archive, "test.plugin", trust.load().policy("test.plugin"));
        try (var first = new PluginRegistry(store, trust, _ -> { throw new AssertionError(); }, _ -> { }, Duration.ofSeconds(2))) {
            assertThrows(IllegalArgumentException.class, () -> first.configureHttpEndpoint("test.plugin", "https://example.org/api", ""));
            first.configureHttpEndpoint("test.plugin", "https://example.org/api", "token", false, "example-service");
            try (var reopened = new PluginRegistry(new PluginStore(directory), trust,
                    _ -> { throw new AssertionError(); }, _ -> { }, Duration.ofSeconds(2))) {
                assertEquals(new PluginRegistry.HttpEndpointConfiguration("https://example.org/api", true, "example-service"),
                        reopened.httpEndpointConfiguration("test.plugin").orElseThrow());
                first.configureHttpEndpoint("test.plugin", "https://example.org/api", "", true, "other-service");
                reopened.refreshDesktopTrust();
                assertEquals("other-service", reopened.httpEndpointConfiguration("test.plugin").orElseThrow().parameter());
                assertTrue(reopened.httpEndpointConfiguration("test.plugin").orElseThrow().credentialConfigured());
                reopened.configureNamedNetworkProfile("test.plugin", null, "Remote", "https://example.org/other", "", false, "remote-model");
                assertEquals(Set.of("Default", "Remote"), reopened.networkProfiles("test.plugin").keySet());
                reopened.activateNetworkProfile("test.plugin", "Default");
                assertEquals("other-service", reopened.httpEndpointConfiguration("test.plugin").orElseThrow().parameter());
                assertTrue(reopened.httpEndpointConfiguration("test.plugin").orElseThrow().credentialConfigured());
                reopened.removeNetworkProfile("test.plugin", "Remote");
                assertEquals(Set.of("Default"), reopened.networkProfiles("test.plugin").keySet());
                reopened.clearHttpEndpoint("test.plugin");
                first.refreshDesktopTrust();
                assertTrue(first.httpEndpointConfiguration("test.plugin").isEmpty());
            }
        }
        try (var reopened = new PluginRegistry(new PluginStore(directory), trust,
                _ -> { throw new AssertionError(); }, _ -> { }, Duration.ofSeconds(2))) {
            assertTrue(reopened.httpEndpointConfiguration("test.plugin").isEmpty());
        }
    }

    @Test void replacementSigningKeyCannotReuseNetworkProfile() throws Exception {
        var fixture = new TestPackages(Set.of("commands"));
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), () -> null);
        byte[] manifest = """
                {"id":"test.plugin","version":"2","apiVersion":2,"minimumApiRevision":5,
                 "publisher":"test","entryPoint":"example.Tools","permissions":["net.http.async"]}
                """.getBytes(StandardCharsets.UTF_8);
        var directory = temporary.resolve("packages");
        var store = new PluginStore(directory);
        byte[] original = fixture.archive(manifest);
        trust.approve(original, fixture.key.getPublic(), Set.of());
        store.install(original, "test.plugin", trust.load().policy("test.plugin"));
        try (var registry = new PluginRegistry(store, trust,
                _ -> { throw new AssertionError(); }, _ -> { }, Duration.ofSeconds(2))) {
            registry.configureHttpEndpoint("test.plugin", "https://example.org/api", "old-token");
        }
        var replacement = new TestPackages(Set.of("commands"));
        byte[] updated = replacement.archive(manifest);
        trust.approve(updated, replacement.key.getPublic(), Set.of());
        store.install(updated, "test.plugin", trust.load().policy("test.plugin"));
        try (var reopened = new PluginRegistry(new PluginStore(directory), trust,
                _ -> { throw new AssertionError(); }, _ -> { }, Duration.ofSeconds(2))) {
            assertTrue(reopened.httpEndpointConfiguration("test.plugin").isEmpty());
        }
    }

    @Test void registryRechecksCurrentSourceBeforeInstallStartAndRestartAndRevokesOnChanges() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "views"));
        var source = new AtomicReference<PluginPolicyFiles.DesktopPolicy>();
        var trust = new DesktopPluginTrust(temporary.resolve("profile"), source::get);
        byte[] archive = fixture.archive(metadata("test.plugin", "document.read", "views", "settings"));
        Path archiveFile = temporary.resolve("candidate.mpx");
        Files.write(archiveFile, archive);
        var store = new PluginStore(temporary.resolve("packages"));
        var response = new ByteArrayOutputStream();
        JsonFrames.write(response, PluginWire.response(1, new PluginContributions(List.of())));
        var revocation = new AtomicBoolean();
        try (var registry = new PluginRegistry(store, trust, verified -> {
            assertEquals(Set.of("document.read", "views"), verified.manifest().permissions());
            return new SandboxProcess() {
                private final InputStream input = new ByteArrayInputStream(response.toByteArray());
                @Override public InputStream input() { return input; }
                @Override public OutputStream output() { return OutputStream.nullOutputStream(); }
                @Override public void close() { }
            };
        }, event -> { }, Duration.ofSeconds(2))) {
            assertThrows(ExecutionException.class, () -> registry.install(archive, "test.plugin").toCompletableFuture().get(4, TimeUnit.SECONDS));
            trust.approve(archive, fixture.key.getPublic(), Set.of("views"));
            assertThrows(ExecutionException.class, () -> registry.install(archive, "test.other").toCompletableFuture().get(4, TimeUnit.SECONDS));
            registry.install(archive, "test.plugin").toCompletableFuture().get(4, TimeUnit.SECONDS);
            var handle = registry.start("test.plugin", Set.of("doc"), denied(), () -> revocation.set(true), Set.of("document.read", "views", "settings"))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(handle.isStopped());
            assertEquals(Set.of("document.read", "views"), handle.capabilities().permissions());
            // Changing to managed mode revokes even identical consent. No refresh call is needed before restart.
            source.set(new PluginPolicyFiles.DesktopPolicy(fixture.policy.withExternalServices(Map.of()), true));
            assertThrows(ExecutionException.class, () -> handle.restart().toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertTrue(handle.isStopped());
            assertTrue(revocation.get());
            handle.termination().toCompletableFuture().get(4, TimeUnit.SECONDS);
            registry.install(archiveFile).toCompletableFuture().get(4, TimeUnit.SECONDS);
            source.set(new PluginPolicyFiles.DesktopPolicy(fixture.policy.withExternalServices(Map.of()), false));
            assertFalse(trust.load().allowsInstallation());
            assertThrows(ExecutionException.class, () -> registry.install(archiveFile).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertThrows(ExecutionException.class, () -> registry.install(archive, "test.plugin").toCompletableFuture().get(4, TimeUnit.SECONDS));
            var managedHandle = registry.start("test.plugin", Set.of("doc"), denied(), () -> { }, Set.of("document.read", "views"))
                    .toCompletableFuture().get(4, TimeUnit.SECONDS);
            assertFalse(managedHandle.isStopped());
            source.set(new PluginPolicyFiles.DesktopPolicy(new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of()).withExternalServices(Map.of()), true));
            assertThrows(ExecutionException.class, () -> registry.install(archiveFile).toCompletableFuture().get(4, TimeUnit.SECONDS));
            assertTrue(managedHandle.isStopped());
            assertThrows(ExecutionException.class, () -> registry.start("test.plugin", Set.of("doc"), denied(), () -> { })
                    .toCompletableFuture().get(4, TimeUnit.SECONDS));
        }
    }

    @EnabledOnOs(OS.LINUX)
    @Test void rejectsUnprotectedOrSymlinkedSystemPathsEvenWhenTargetIsMissing() throws Exception {
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(temporary.resolve("missing/policy.json")));
        Path link = temporary.resolve("link");
        Files.createSymbolicLink(link, temporary.resolve("absent"));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(link));
    }

    private static byte[] metadata(String id, String required, String firstOptional, String secondOptional) {
        return """
                {"id":"%s","version":"2","apiVersion":2,"publisher":"test","entryPoint":"example.Tools",
                "permissions":["%s"],"optionalPermissions":["%s","%s"]}
                """.formatted(id, required, firstOptional, secondOptional).getBytes(StandardCharsets.UTF_8);
    }

    private static PluginContext denied() {
        return new PluginContext() {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) { return CompletableFuture.failedFuture(new SecurityException()); }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        };
    }

    private static List<GitHubCatalog.Entry> signedCatalog(TestPackages fixture, String json) throws Exception {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        var signer = java.security.Signature.getInstance("Ed25519");
        signer.initSign(fixture.key.getPrivate());
        signer.update(bytes);
        return GitHubCatalog.parse(bytes, signer.sign(), fixture.key.getPublic());
    }

    @Test void catalogAuthenticatesBeforeParsingAndRejectsDuplicateOrInvalidEntries() throws Exception {
        var fixture = new TestPackages();
        String item = """
                {"id":"mardexas.tasks","version":"1.0.0","name":"Tasks","description":"Example",
                 "permissions":"document.read","revision":1,"sha256":"%s"}
                """.formatted("1".repeat(64));
        String json = """
                {"tag":"v1.0.0","plugins":[%s]}
                """.formatted(item);
        var entries = signedCatalog(fixture, json);
        assertEquals(1, entries.size());
        var entry = entries.getFirst();
        assertEquals("mardexas.tasks", entry.id());
        assertEquals("v1.0.0", entry.tag());
        assertTrue(entry.compatible());
        assertThrows(UnsupportedOperationException.class, entries::clear);
        assertThrows(SecurityException.class, () -> GitHubCatalog.parse("invalid".getBytes(StandardCharsets.UTF_8),
                new byte[64]));
        for (String invalid : List.of(json.replace("v1.0.0", "latest"), json.replace("mardexas.tasks", "other.tasks"),
                json.replace("\"1.0.0\"", "\"1.0\""), json.replace("1".repeat(64), "bad"),
                json.replace(item, item + "," + item))) {
            assertThrows(IOException.class, () -> signedCatalog(fixture, invalid));
        }
    }

    @Test void downloadRequiresMatchingDigestPublisherIdentityAndVersion() throws Exception {
        var fixture = new TestPackages();
        var manifest = PluginWire.JSON.toJsonTree(fixture.manifest).getAsJsonObject();
        manifest.addProperty("publisher", "mardexas");
        manifest.addProperty("id", "mardexas.tasks");
        byte[] bytes = fixture.archive(manifest.toString().getBytes(StandardCharsets.UTF_8));
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        var entry = new GitHubCatalog.Entry("v1.0.0", "mardexas.tasks", "1.0.0", "Tasks", "", "", 1, hash);
        GitHubCatalog.verifyPackage(entry, bytes, fixture.key.getPublic());
        assertThrows(SecurityException.class, () -> GitHubCatalog.verifyPackage(entry, new byte[0], fixture.key.getPublic()));
        for (var mismatch : List.of(
                new GitHubCatalog.Entry("v1.0.0", "mardexas.other", "1.0.0", "Tasks", "", "", 1, hash),
                new GitHubCatalog.Entry("v1.0.0", "mardexas.tasks", "2.0.0", "Tasks", "", "", 1, hash))) {
            assertThrows(SecurityException.class, () -> GitHubCatalog.verifyPackage(mismatch, bytes, fixture.key.getPublic()));
        }
        manifest.addProperty("publisher", "other");
        byte[] other = fixture.archive(manifest.toString().getBytes(StandardCharsets.UTF_8));
        String otherHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(other));
        var otherEntry = new GitHubCatalog.Entry("v1.0.0", "mardexas.tasks", "1.0.0", "Tasks", "", "", 1, otherHash);
        assertThrows(SecurityException.class, () -> GitHubCatalog.verifyPackage(otherEntry, other, fixture.key.getPublic()));
    }

    @Test void catalogRechecksPolicyAndDestinationOnEveryRedirect() throws Exception {
        var visited = new java.util.ArrayList<String>();
        byte[] body = {1, 2, 3};
        var bytes = GitHubCatalog.fetch("latest/download/catalog.json", 65536, () -> true, (request, limit) -> {
            assertEquals(65536, limit);
            visited.add(request.uri().getHost());
            return switch (visited.size()) {
                case 1 -> new GitHubCatalog.Response(302, "/releases/download/catalog.json", null);
                case 2 -> new GitHubCatalog.Response(307, "https://objects.githubusercontent.com/catalog", null);
                default -> new GitHubCatalog.Response(200, null, body);
            };
        });
        assertArrayEquals(body, bytes);
        assertEquals(List.of("github.com", "github.com", "objects.githubusercontent.com"), visited);
        for (String url : List.of("http://github.com/x", "https://example.org/x",
                "https://user@github.com/x", "https://github.com:443/x")) {
            assertThrows(IOException.class, () -> GitHubCatalog.fetch("catalog", 64, () -> true,
                    (request, limit) -> new GitHubCatalog.Response(302, url, null)));
        }
        var allowed = new AtomicBoolean(true);
        assertThrows(SecurityException.class, () -> GitHubCatalog.fetch("catalog", 64, allowed::get, (request, limit) -> {
            allowed.set(false);
            return new GitHubCatalog.Response(301, "/catalog", null);
        }));
        for (var response : List.of(new GitHubCatalog.Response(404, null, null),
                new GitHubCatalog.Response(302, null, null), new GitHubCatalog.Response(308, "/loop", null))) {
            assertThrows(IOException.class, () -> GitHubCatalog.fetch("catalog", 64, () -> true,
                    (request, limit) -> response));
        }
    }
}
