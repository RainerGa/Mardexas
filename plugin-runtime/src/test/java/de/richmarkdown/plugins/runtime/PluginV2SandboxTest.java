/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import de.richmarkdown.plugins.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "mardexas.sandbox.tests", matches = "true")
class PluginV2SandboxTest {
    @TempDir Path temporary;

    @Test void negotiatedV2PluginKeepsDocumentRegistrationAcrossRunnerRecycling() throws Exception {
        var fixture = new TestPackages(Set.of("document.read", "commands", "settings"));
        byte[] metadata = ("""
                {"id":"test.plugin","version":"2","apiVersion":2,"publisher":"test",
                 "entryPoint":"%s","permissions":["document.read","commands"],"optionalPermissions":["settings"]}
                """).formatted(FixturePluginV2.class.getName()).getBytes(StandardCharsets.UTF_8);
        var jarBytes = new ByteArrayOutputStream();
        String resource = FixturePluginV2.class.getName().replace('.', '/') + ".class";
        try (var jar = new JarOutputStream(jarBytes); var input = FixturePluginV2.class.getResourceAsStream("/" + resource)) {
            jar.putNextEntry(new JarEntry(resource));
            java.util.Objects.requireNonNull(input).transferTo(jar);
            jar.closeEntry();
        }
        Path archive = temporary.resolve("v2.mpx");
        Files.write(archive, PluginPackager.sign(metadata, jarBytes.toByteArray(), fixture.key.getPrivate()));
        var store = new PluginStore(temporary.resolve("store"));
        store.install(archive, fixture.policy);
        var launcher = SandboxLaunchers.fromInstallation(temporary.resolve("work"));
        var reads = new AtomicInteger();
        class Host implements PluginContext, PluginDocumentReads.Provider {
            @Override public CompletionStage<DocumentSnapshot> readDocument(String id) {
                return CompletableFuture.failedFuture(new AssertionError("V1 host path used for v2"));
            }
            @Override public CompletionStage<DocumentSnapshot> readDocumentV2(String id) {
                reads.incrementAndGet();
                return CompletableFuture.completedFuture(new DocumentSnapshot(id, 7, "界😀".repeat(150_000), false));
            }
            @Override public CompletionStage<Long> applyEdit(DocumentEdit edit) { return CompletableFuture.failedFuture(new SecurityException()); }
        }
        var context = new Host();
        try (var registry = new PluginRegistry(store, fixture.policy, launcher, event -> { }, Duration.ofSeconds(25))) {
            var registration = registry.registerDocument("test.plugin", "doc", context, () -> { }, Set.of("document.read", "commands"))
                    .toCompletableFuture().get(30, TimeUnit.SECONDS);
            var handle = registration.handle();
            handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(30, TimeUnit.SECONDS);
            handle.restart().toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertSame(handle, registration.handle());
            handle.execute(new PluginCommand("probe", "doc")).toCompletableFuture().get(30, TimeUnit.SECONDS);
            assertEquals(2, reads.get());
            registration.close();
            handle.termination().toCompletableFuture().get(10, TimeUnit.SECONDS);
        }
    }

}
