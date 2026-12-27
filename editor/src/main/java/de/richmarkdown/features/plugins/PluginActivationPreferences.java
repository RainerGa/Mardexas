/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.features.plugins;

import de.richmarkdown.i18n.I18n;
import de.richmarkdown.plugins.PluginPackages;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** Desktop startup choices. These never grant trust or permissions. */
final class PluginActivationPreferences {
    private static final String PREFIX = "plugins.enabled.";
    private PluginActivationPreferences() { }

    static Map<String, String> read() {
        var choices = new TreeMap<String, String>();
        I18n.preferences().forEach((key, value) -> {
            if (key.startsWith(PREFIX) && !value.isEmpty()) choices.put(key.substring(PREFIX.length()), value);
        });
        return choices;
    }

    static String identity(PluginPackages.Verified plugin, PublicKey publisher) throws GeneralSecurityException {
        var hash = MessageDigest.getInstance("SHA-256");
        hash.update(publisher.getEncoded());
        hash.update(plugin.manifest().version().getBytes(StandardCharsets.UTF_8));
        hash.update((byte) 0);
        return HexFormat.of().formatHex(hash.digest(plugin.jar()));
    }

    static void forget(String id) {
        I18n.setPreference(PREFIX + id, "");
    }

    static CompletionStage<Void> rememberAfterSuccess(String id, String identity, CompletionStage<?> activation) {
        return activation.thenRun(() -> I18n.setPreference(PREFIX + id, identity));
    }

    static CompletionStage<Void> restore(Map<String, String> verified, Function<String, CompletionStage<?>> enable) {
        var pending = new java.util.ArrayList<CompletableFuture<Throwable>>();
        read().forEach((id, identity) -> {
            if (!identity.equals(verified.get(id))) return;
            try {
                pending.add(enable.apply(id).<Throwable>handle((value, failure) ->
                        failure == null ? null : new IllegalStateException(id, failure)).toCompletableFuture());
            } catch (RuntimeException failure) {
                pending.add(CompletableFuture.completedFuture(new IllegalStateException(id, failure)));
            }
        });
        return CompletableFuture.allOf(pending.toArray(CompletableFuture<?>[]::new)).thenRun(() -> {
            var failures = pending.stream().map(CompletableFuture::join).filter(java.util.Objects::nonNull).toList();
            if (!failures.isEmpty()) {
                var combined = new IllegalStateException("Plugin startup failed", failures.getFirst());
                failures.stream().skip(1).forEach(combined::addSuppressed);
                throw combined;
            }
        });
    }
}
