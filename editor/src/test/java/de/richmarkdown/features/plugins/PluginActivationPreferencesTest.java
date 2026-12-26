/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.PluginPackages;
import de.richmarkdown.settings.ApplicationSettings;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

class PluginActivationPreferencesTest {
    @TempDir Path profile;

    @BeforeEach void reopen() { I18n.setSettingsStore(new ApplicationSettings(profile)); }
    @AfterEach void reset() { I18n.resetSettingsStore(); }

    @Test void onlySuccessfulActivationSurvivesReopeningAndExplicitDisableClearsIt() {
        var pending = new CompletableFuture<Void>();
        var saved = PluginActivationPreferences.rememberAfterSuccess("example.one", "v1", pending);
        assertTrue(PluginActivationPreferences.read().isEmpty());
        pending.complete(null);
        saved.toCompletableFuture().join();
        var failed = PluginActivationPreferences.rememberAfterSuccess("example.two", "v2",
                CompletableFuture.failedFuture(new SecurityException()));
        assertThrows(CompletionException.class, () -> failed.toCompletableFuture().join());
        reopen();
        var launched = new ArrayList<String>();
        var installed = Map.of("example.one", "v1", "example.two", "v2");
        PluginActivationPreferences.restore(installed, id -> {
            launched.add(id);
            return CompletableFuture.completedFuture(null);
        }).toCompletableFuture().join();
        assertEquals(List.of("example.one"), launched);
        PluginActivationPreferences.forget("example.one");
        reopen();
        PluginActivationPreferences.restore(installed, id -> fail(id)).toCompletableFuture().join();
    }

    @Test void skipsUnverifiedAndChangedPackagesAndContinuesAfterStartupFailure() {
        for (String id : List.of("denied", "changed", "failed", "working")) {
            PluginActivationPreferences.rememberAfterSuccess(id, "original", CompletableFuture.completedFuture(null));
        }
        reopen();
        var started = new ArrayList<String>();
        var result = PluginActivationPreferences.restore(
                Map.of("changed", "new", "failed", "original", "working", "original"), id -> {
                    started.add(id);
                    if (id.equals("failed")) throw new SecurityException();
                    return CompletableFuture.completedFuture(null);
                });
        assertThrows(CompletionException.class, () -> result.toCompletableFuture().join());
        assertEquals(List.of("failed", "working"), started);
    }

    @Test void startupReportsAllFailedPluginIdentitiesAndCauses() {
        for (String id : List.of("example.one", "example.two")) {
            PluginActivationPreferences.rememberAfterSuccess(id, "original", CompletableFuture.completedFuture(null));
        }
        var result = PluginActivationPreferences.restore(Map.of("example.one", "original", "example.two", "original"),
                id -> CompletableFuture.failedFuture(new IllegalStateException("Missing " + id)));
        var failure = assertThrows(CompletionException.class, () -> result.toCompletableFuture().join()).getCause();
        assertEquals("example.one", failure.getCause().getMessage());
        assertEquals("Missing example.one", failure.getCause().getCause().getMessage());
        assertEquals("example.two", failure.getSuppressed()[0].getMessage());
        assertEquals("Missing example.two", failure.getSuppressed()[0].getCause().getMessage());
    }

    @Test void changedExecutableOrPublisherRequiresFreshActivation() throws Exception {
        var keys = KeyPairGenerator.getInstance("Ed25519");
        var publisher = keys.generateKeyPair().getPublic();
        var manifest = new PluginManifest("example.one", "1", 2, "example", "example.Main", Set.of());
        var original = new PluginPackages.Verified(manifest, new byte[]{1});
        var identity = PluginActivationPreferences.identity(original, publisher);
        assertEquals(identity, PluginActivationPreferences.identity(original, publisher));
        assertNotEquals(identity, PluginActivationPreferences.identity(original, keys.generateKeyPair().getPublic()));
        assertNotEquals(identity, PluginActivationPreferences.identity(
                new PluginPackages.Verified(manifest, new byte[]{2}), publisher));
    }
}
