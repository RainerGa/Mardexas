/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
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

    @Test void inspectsLegacyAndSelfContainedPackagesWithoutAnAdministratorPolicy() throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var policy = new PluginPolicy(Map.of("example", key.getPublic()), Set.of("example.tools"), Set.of(), Set.of("commands"));
        byte[] executable = {1, 2, 3};
        byte[] legacy = PluginPackager.sign(MANIFEST, executable, key.getPrivate());
        assertThrows(PluginPackages.MissingPublisherKeyException.class, () -> PluginPackages.inspect(legacy, null));
        var legacyInspection = PluginPackages.inspect(legacy, key.getPublic());
        assertEquals(PluginPackages.readMetadata(MANIFEST), legacyInspection.metadata());
        assertEquals(key.getPublic(), legacyInspection.publisherKey());
        byte[] embedded = PluginPackager.sign(MANIFEST, executable, key.getPrivate(), key.getPublic());
        assertEquals(legacyInspection, PluginPackages.inspect(embedded, null));
        assertEquals(legacyInspection, PluginPackages.inspect(embedded, key.getPublic()));
        assertArrayEquals(executable, PluginPackages.verify(embedded, policy).jar());

        var foreign = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        assertThrows(SecurityException.class, () -> PluginPackages.inspect(legacy, foreign.getPublic()));
        assertThrows(SecurityException.class, () -> PluginPackages.inspect(embedded, foreign.getPublic()));
        var wrongPolicy = new PluginPolicy(Map.of("example", foreign.getPublic()), Set.of("example.tools"), Set.of(), Set.of("commands"));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(embedded, wrongPolicy));
        var blockedPolicy = new PluginPolicy(Map.of("example", key.getPublic()), Set.of("example.tools"), Set.of("example.tools"), Set.of("commands"));
        assertThrows(SecurityException.class, () -> PluginPackages.verify(embedded, blockedPolicy));
    }

    @Test void cliChecksThatTheEmbeddedPublicKeyMatchesBeforeWriting(@TempDir Path directory) throws Exception {
        var key = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        var foreign = KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
        Path manifest = Files.write(directory.resolve("manifest.json"), MANIFEST);
        Path jar = Files.write(directory.resolve("plugin.jar"), new byte[]{1, 2, 3});
        Path privateKey = Files.write(directory.resolve("publisher-private.pk8"), key.getPrivate().getEncoded());
        Path publicKey = Files.write(directory.resolve("publisher-public.der"), foreign.getPublic().getEncoded());
        Path output = directory.resolve("package.mpx");
        String[] args = {manifest.toString(), jar.toString(), privateKey.toString(), output.toString(), publicKey.toString()};
        assertThrows(SecurityException.class, () -> PluginPackager.main(args));
        assertFalse(Files.exists(output));
        Files.write(publicKey, key.getPublic().getEncoded());
        PluginPackager.main(args);
        assertEquals(key.getPublic(), PluginPackages.inspect(Files.readAllBytes(output), null).publisherKey());
    }
}
