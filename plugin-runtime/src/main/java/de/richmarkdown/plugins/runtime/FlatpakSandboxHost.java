/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Trusted Flatpak-to-host transport. Only the broker, never the isolated plugin, owns this portal. */
final class FlatpakSandboxHost {
    private static final Path ROOT = java.util.Objects.requireNonNull(Path.of("").toAbsolutePath().getRoot(), "Filesystem root required");
    private static final Path APP = ROOT.resolve("app");
    private static final Path USR = ROOT.resolve("usr");
    private final Path app;
    private final Path runtime;
    private final Path home;
    private final long uid;

    private FlatpakSandboxHost(Path app, Path runtime, Path home, long uid) {
        this.app = app; this.runtime = runtime; this.home = home; this.uid = uid;
    }

    static FlatpakSandboxHost current() throws IOException {
        Path info = ROOT.resolve(".flatpak-info");
        if (!Files.exists(info)) return null;
        if (!Files.isExecutable(USR.resolve("bin/flatpak-spawn"))) throw new IOException("Flatpak host bridge missing");
        byte[] bytes;
        try (var input = Files.newInputStream(info)) { bytes = input.readNBytes(65537); }
        if (bytes.length > 65536) throw new IOException("Flatpak instance metadata budget");
        Path userHome = Path.of(System.getProperty("user.home")).toRealPath();
        long userId = LinuxSandboxLauncher.currentUid();
        return parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8), userHome, userId);
    }

    static FlatpakSandboxHost parse(String text, Path home, long uid) throws IOException {
        var instance = new HashMap<String, String>();
        boolean inInstance = false;
        for (String line : text.lines().toList()) {
            String value = line.strip();
            if (value.startsWith("[")) { inInstance = value.equals("[Instance]"); continue; }
            int split = value.indexOf('=');
            if (inInstance && split > 0) {
                String key = value.substring(0, split);
                if (instance.putIfAbsent(key, value.substring(split + 1)) != null) throw new IOException("Duplicate Flatpak metadata");
            }
        }
        if (uid < 0 || !home.isAbsolute()) throw new IOException("Invalid Flatpak host identity");
        return new FlatpakSandboxHost(absolute(instance.get("app-path")), absolute(instance.get("runtime-path")), home, uid);
    }

    private static Path absolute(String value) throws IOException {
        if (value == null || value.isBlank() || value.indexOf('\\') >= 0
                || value.chars().anyMatch(Character::isISOControl)) throw new IOException("Flatpak deployment path missing");
        Path path = Path.of(value);
        if (!path.isAbsolute() || !path.equals(path.normalize())) throw new IOException("Invalid Flatpak deployment path");
        return path;
    }

    String path(Path local) throws IOException {
        Path path = local.toAbsolutePath().normalize();
        if (path.startsWith(APP)) return app.resolve(APP.relativize(path)).toString();
        if (path.startsWith(USR)) return runtime.resolve(USR.relativize(path)).toString();
        if (path.startsWith(home)) return path.toString();
        throw new IOException("Flatpak runner files must be in the deployment or persistent home");
    }

    List<String> command(List<String> arguments) {
        var result = new ArrayList<>(List.of("/usr/bin/flatpak-spawn", "--host", "--watch-bus", "--clear-env",
                "--env=XDG_RUNTIME_DIR=/run/user/" + uid, "--env=PATH=/usr/bin:/bin"));
        result.addAll(arguments);
        return List.copyOf(result);
    }
}
