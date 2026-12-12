/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.security.KeyPairGenerator;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PluginPackagerTest {
    private static final byte[] MANIFEST = ("{\"id\":\"example.tools\",\"version\":\"1.0\",\"apiVersion\":1,"
            + "\"publisher\":\"example\",\"entryPoint\":\"example.Tools\",\"permissions\":[\"commands\"]}")
            .getBytes(StandardCharsets.UTF_8);

    @Test void signsOfflineAndVerificationAuthenticatesBothInputs() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("example", key.getPublic()), Set.of("example.tools"), Set.of(), Set.of("commands"));
        byte[] executable = {1, 2, 3};
        byte[] archive = PluginPackager.sign(MANIFEST, executable, key.getPrivate());
        var verified = PluginPackages.verify(archive, policy);
        assertEquals("example.tools", verified.manifest().id());
        assertArrayEquals(executable, verified.jar());
        var foreign = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        assertThrows(SecurityException.class, () -> PluginPackages.verify(archive,
                new PluginPolicy(Map.of("example", foreign.getPublic()), Set.of("example.tools"), Set.of(), Set.of("commands"))));
    }

    @Test void refusesAmbiguousOrUnsupportedManifestBeforeSigning() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var duplicate = new String(MANIFEST, StandardCharsets.UTF_8).replace("\"version\":", "\"id\":\"other.tools\",\"version\":");
        assertThrows(java.io.IOException.class, () -> PluginPackager.sign(duplicate.getBytes(StandardCharsets.UTF_8), new byte[0], key.getPrivate()));
        var unsupported = new String(MANIFEST, StandardCharsets.UTF_8).replace("commands", "host.unrestricted");
        assertThrows(java.io.IOException.class, () -> PluginPackages.readManifest(unsupported.getBytes(StandardCharsets.UTF_8)));
    }
}
