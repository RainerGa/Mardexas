/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginPolicyFilesTest {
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
    }
}
