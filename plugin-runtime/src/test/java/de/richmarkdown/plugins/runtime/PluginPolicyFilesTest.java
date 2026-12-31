/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.security.spec.InvalidKeySpecException;
import java.util.Base64;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginPolicyFilesTest {
    private static final String EMPTY_POLICY = """
            {"publishers":{},"allowedIds":[],"blockedIds":[],"permissions":[]}
            """;

    @Test void policyBudgetsAndExplicitTrustRejectInvalidTypesAndEntries() throws Exception {
        var empty = PluginPolicyFiles.parseServices(EMPTY_POLICY.getBytes(StandardCharsets.UTF_8));
        assertTrue(empty.trust().allowedIds().isEmpty());
        assertTrue(empty.http().isEmpty());
        assertEquals(new PluginPolicyFiles.DesktopPolicy(empty, true),
                PluginPolicyFiles.parseDesktop(EMPTY_POLICY.getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(new byte[0]));
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(new byte[65537]));
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseServices("{\"allowGitHub\":false}".getBytes(StandardCharsets.UTF_8)));
        for (String invalid : List.of(
                EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[\"\"]"),
                EMPTY_POLICY.replace("\"blockedIds\":[]", "\"blockedIds\":[\"dup\",\"dup\"]"),
                EMPTY_POLICY.replace("\"allowedIds\":[]", "\"allowedIds\":[true]"),
                EMPTY_POLICY.replace("\"publishers\":{}", "\"publishers\":{\" \":\"AA==\"}"),
                EMPTY_POLICY.replace("\"publishers\":{}", "\"publishers\":{\"example\":\"!\"}"),
                EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[],\"http\":[]"),
                EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[],\"http\":{\"example.tools\":[]}"),
                EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[],\"http\":{\"example.tools\":{}}"))) {
            assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(invalid.getBytes(StandardCharsets.UTF_8)), invalid);
        }
        String invalidKey = EMPTY_POLICY.replace("\"publishers\":{}", "\"publishers\":{\"example\":\"AA==\"}");
        assertThrows(InvalidKeySpecException.class, () -> PluginPolicyFiles.parseDesktop(invalidKey.getBytes(StandardCharsets.UTF_8)));
        String ids = java.util.stream.IntStream.range(0, 1025).mapToObj(i -> "\"plugin" + i + "\"")
                .collect(java.util.stream.Collectors.joining(","));
        String oversized = EMPTY_POLICY.replace("\"allowedIds\":[]", "\"allowedIds\":[" + ids + "]");
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(oversized.getBytes(StandardCharsets.UTF_8)));
        String keys = java.util.stream.IntStream.range(0, 129).mapToObj(i -> "\"publisher" + i + "\":\"AA==\"")
                .collect(java.util.stream.Collectors.joining(","));
        String manyKeys = EMPTY_POLICY.replace("\"publishers\":{}", "\"publishers\":{" + keys + "}");
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(manyKeys.getBytes(StandardCharsets.UTF_8)));
        String rules = String.join(",", java.util.Collections.nCopies(17, "{\"origin\":\"https://example.org\",\"path\":\"/\"}"));
        String manyRules = EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[],\"http\":{\"example.tools\":[" + rules + "]}");
        assertThrows(IOException.class, () -> PluginPolicyFiles.parseDesktop(manyRules.getBytes(StandardCharsets.UTF_8)));
    }

    @Test void rejectsExcessiveNetworkScopesBeforeParsingTheirContents() {
        String scopes = java.util.stream.IntStream.range(0, 129)
                .mapToObj(i -> "\"plugin" + i + "\":[]")
                .collect(java.util.stream.Collectors.joining(","));
        String document = EMPTY_POLICY.replace("\"permissions\":[]", "\"permissions\":[],\"http\":{" + scopes + "}");
        var failure = assertThrows(IOException.class,
                () -> PluginPolicyFiles.parseDesktop(document.getBytes(StandardCharsets.UTF_8)));
        assertEquals("HTTP policy budget", failure.getMessage());
    }

    @Test @EnabledOnOs(OS.LINUX)
    void missingSystemPolicyAllowsPersonalApprovals() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(FlatpakSandboxHost.current() == null
                && Files.notExists(PluginPolicyFiles.SYSTEM_POLICY, java.nio.file.LinkOption.NOFOLLOW_LINKS));
        assertNull(PluginPolicyFiles.readOptionalSystem());
    }

    @Test @EnabledOnOs(OS.LINUX)
    void missingProtectedPolicyDiffersFromAnUntrustedOrInvalidPath() throws Exception {
        Path absent = Path.of("/").resolve("missing-" + java.util.UUID.randomUUID()).resolve("policy.json");
        assertNull(PluginPolicyFiles.readOptionalLinux(absent));
        assertThrows(java.nio.file.NoSuchFileException.class, () -> PluginPolicyFiles.read(absent));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(Path.of("/")));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(temporary.resolve("missing.json")));
        Path alias = Files.createSymbolicLink(temporary.resolve("policy.json"), temporary.resolve("absent.json"));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(alias));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.read(alias));
    }

    @org.junit.jupiter.api.Test
    void standaloneGitHubBlockPreservesPersonalTrust(@org.junit.jupiter.api.io.TempDir java.nio.file.Path directory) throws Exception {
        var policy = PluginPolicyFiles.parseDesktop("{\"allowGitHub\":false}".getBytes(StandardCharsets.UTF_8));
        var trust = new DesktopPluginTrust(directory, () -> policy).load();
        assertFalse(trust.managed());
        assertTrue(trust.allowsInstallation());
        assertFalse(trust.allowsGitHub());
        assertThrows(Exception.class, () -> PluginPolicyFiles.parseDesktop("{\"allowGitHub\":0}".getBytes(StandardCharsets.UTF_8)));
    }
    @TempDir Path temporary;
    @Test void parsesTrustWithoutPermissiveDefaultsAndRejectsDuplicateFields() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String document = "{\"publishers\":{\"example\":\"" + Base64.getEncoder().encodeToString(key.getPublic().getEncoded())
                + "\"},\"allowedIds\":[\"example.tools\"],\"blockedIds\":[],\"permissions\":[\"commands\"]}";
        var policy = PluginPolicyFiles.parse(document.getBytes(StandardCharsets.UTF_8));
        assertEquals(key.getPublic(), policy.publishers().get("example"));
        assertEquals(java.util.Set.of("commands"), policy.permissions());
        assertThrows(Exception.class, () -> PluginPolicyFiles.parse(document.replace("\"blockedIds\":[]", "\"blockedIds\":[],\"blockedIds\":[]")
                .getBytes(StandardCharsets.UTF_8)));
        assertThrows(Exception.class, () -> PluginPolicyFiles.parse("{}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test void parsesExplicitNetworkRulesAndRejectsUnknownOrEscapingScopes() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        String document = "{\"publishers\":{\"example\":\"" + Base64.getEncoder().encodeToString(key.getPublic().getEncoded())
                + "\"},\"allowedIds\":[\"example.tools\"],\"blockedIds\":[],\"permissions\":[\"net.http\"],"
                + "\"http\":{\"example.tools\":[{\"origin\":\"https://example.org\",\"path\":\"/public\"}]}}";
        var rules = PluginPolicyFiles.parseServices(document.getBytes(StandardCharsets.UTF_8));
        assertTrue(rules.http().get("example.tools").iterator().next().allows(java.net.URI.create("https://example.org/public/item")));
        assertFalse(rules.http().get("example.tools").iterator().next().allows(java.net.URI.create("https://example.org/publicity")));
        assertThrows(Exception.class, () -> PluginPolicyFiles.parseServices(document.replace("/public", "/../private").getBytes(StandardCharsets.UTF_8)));
        assertThrows(Exception.class, () -> PluginPolicyFiles.parseServices(document.replace("\"path\":", "\"unknown\":").getBytes(StandardCharsets.UTF_8)));
    }

    @Test void policyNamesAcceptTheExactLimitAndRejectLongerIdentifiers() throws Exception {
        String id = "a".repeat(128);
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPublic();
        String encoded = Base64.getEncoder().encodeToString(key.getEncoded());
        String publishers = EMPTY_POLICY.replace("\"publishers\":{}", "\"publishers\":{\"" + id + "\":\"" + encoded + "\"}");
        assertEquals(key, PluginPolicyFiles.parse(publishers.getBytes(StandardCharsets.UTF_8)).publishers().get(id));
        assertThrows(IOException.class, () -> PluginPolicyFiles.parse(
                publishers.replace(id, id + "a").getBytes(StandardCharsets.UTF_8)));
        for (String field : List.of("allowedIds", "blockedIds", "permissions")) {
            String values = EMPTY_POLICY.replace("\"" + field + "\":[]", "\"" + field + "\":[\"" + id + "a\"]");
            assertThrows(IOException.class, () -> PluginPolicyFiles.parse(values.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test void centralInstallationFlagDefaultsToEnabledAndRequiresABoolean() throws Exception {
        String policy = "{\"publishers\":{},\"allowedIds\":[],\"blockedIds\":[],\"permissions\":[]}";
        assertTrue(PluginPolicyFiles.parseDesktop(policy.getBytes(StandardCharsets.UTF_8)).allowInstallation());
        String controlled = policy.replace("{\"publishers\"", "{\"allowInstallation\":false,\"publishers\"");
        assertFalse(PluginPolicyFiles.parseDesktop(controlled.getBytes(StandardCharsets.UTF_8)).allowInstallation());
        assertEquals(PluginPolicyFiles.parse(policy.getBytes(StandardCharsets.UTF_8)), PluginPolicyFiles.parse(controlled.getBytes(StandardCharsets.UTF_8)));
        assertThrows(java.io.IOException.class, () -> PluginPolicyFiles.parseDesktop(
                controlled.replace("false", "\"false\"").getBytes(StandardCharsets.UTF_8)));
    }

    @EnabledOnOs(OS.LINUX)
    @Test void rejectsPolicyFromUserWritableDirectory() throws Exception {
        var file = temporary.resolve("policy.json");
        Files.writeString(file, "{}");
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.read(file));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readServices(file));
        assertThrows(SecurityException.class, () -> PluginPolicyFiles.readOptionalLinux(file));
    }
}
