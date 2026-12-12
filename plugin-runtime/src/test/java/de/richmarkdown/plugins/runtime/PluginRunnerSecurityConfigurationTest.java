/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.LinkOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PluginRunnerSecurityConfigurationTest {
    @TempDir Path temporary;
    @Test void materializesOnlySelectedTrustedFilesAndCleansUp() throws Exception {
        Path home = temporary.resolve("jdk"); Path source = Files.createDirectories(home.resolve("conf/security/policy"));
        Path external = temporary.resolve("system-config"); Files.writeString(external,"security.provider.1=SUN\n");
        Files.createSymbolicLink(source.getParent().resolve("java.security"),external);
        Files.writeString(source.resolve("selected.policy"),"limited literal policy");
        Files.writeString(temporary.resolve("unrelated.secret"),"unrelated");
        Path stage = Files.createDirectory(temporary.resolve("stage"));
        Path copy = RunnerSecurityConfiguration.copy(home,stage);
        assertFalse(Files.isSymbolicLink(copy.resolve("java.security")));
        assertEquals(Files.readString(external),Files.readString(copy.resolve("java.security")));
        assertEquals("limited literal policy",Files.readString(copy.resolve("policy/selected.policy")));
        assertFalse(Files.exists(copy.resolve("unrelated.secret")));
        Files.writeString(external,"changed"); assertTrue(Files.readString(copy.resolve("java.security")).contains("SUN"));
        RunnerSecurityConfiguration.remove(stage); assertFalse(Files.exists(copy,LinkOption.NOFOLLOW_LINKS));
    }
    @Test void directoryAliasesAndOversizedConfigurationAreRejected() throws Exception {
        Path home = temporary.resolve("jdk"); Path source = Files.createDirectories(home.resolve("conf/security"));
        Files.writeString(source.resolve("java.security"),"literal");
        Files.createSymbolicLink(source.resolve("external"),temporary);
        Path first = Files.createDirectory(temporary.resolve("first"));
        assertThrows(java.io.IOException.class,()->RunnerSecurityConfiguration.copy(home,first)); RunnerSecurityConfiguration.remove(first);
        Files.delete(source.resolve("external")); Files.write(source.resolve("oversized"),new byte[1024*1024+1]);
        Path second = Files.createDirectory(temporary.resolve("second"));
        assertThrows(java.io.IOException.class,()->RunnerSecurityConfiguration.copy(home,second)); RunnerSecurityConfiguration.remove(second);
    }
}
