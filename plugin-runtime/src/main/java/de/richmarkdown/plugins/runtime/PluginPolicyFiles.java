/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginPolicy;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;

/** Protected administrator policy loader. */
public final class PluginPolicyFiles {
    /** Fixed desktop trust location. Embedded hosts can instead supply their own protected policy source. */
    public static final Path SYSTEM_POLICY = System.getProperty("os.name").startsWith("Windows")
            ? Path.of(java.util.Objects.requireNonNullElse(System.getenv("ProgramFiles"), "C:\\Program Files"), "Mardexas", "plugins", "policy.json")
            : Path.of("/etc/mardexas/plugins/policy.json");
    private PluginPolicyFiles() { }

    /** Requires root ownership, no symbolic links, and no group/other writes through the entire path. */
    public static PluginPolicy read(Path file) throws IOException, GeneralSecurityException { return readServices(file).trust(); }

    /** Reads the same protected policy with optional per-plugin HTTP endpoint grants. */
    public static de.richmarkdown.plugins.PluginServicePolicy readServices(Path file) throws IOException, GeneralSecurityException {
        if (System.getProperty("os.name").startsWith("Windows")) return parseServices(WindowsSandboxLauncher.readPolicy(file));
        if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Protected policy loader unavailable");
        return parseServices(readLinux(file));
    }

    private static byte[] readLinux(Path file) throws IOException {
        Path absolute = file.toAbsolutePath().normalize();
        for (Path part = absolute; part != null; part = part.getParent()) {
            requireProtectedLinux(part, !part.equals(absolute));
        }
        byte[] bytes;
        try (var input = Files.newInputStream(absolute, LinkOption.NOFOLLOW_LINKS)) {
            bytes = input.readNBytes(65537);
        }
        if (bytes.length == 0 || bytes.length > 65536) throw new IOException("Invalid policy size");
        return bytes;
    }

    record DesktopPolicy(de.richmarkdown.plugins.PluginServicePolicy services, boolean allowInstallation, boolean allowGitHub) {
        DesktopPolicy(de.richmarkdown.plugins.PluginServicePolicy services, boolean allowInstallation) {
            this(services, allowInstallation, true);
        }
    }

    /** Returns null only when the protected system location is genuinely absent. */
    static DesktopPolicy readOptionalSystem() throws IOException, GeneralSecurityException {
        if (System.getProperty("os.name").startsWith("Windows")) {
            byte[] bytes = WindowsSandboxLauncher.readSystemPolicy();
            return bytes == null ? null : parseDesktop(bytes);
        }
        if (!System.getProperty("os.name").equals("Linux")) throw new IOException("Protected policy loader unavailable");
        var flatpak = FlatpakSandboxHost.current();
        if (flatpak != null) {
            byte[] bytes = flatpak.readSystemPolicy();
            return bytes == null ? null : parseDesktop(bytes);
        }
        return readOptionalLinux(SYSTEM_POLICY);
    }

    static DesktopPolicy readOptionalLinux(Path file) throws IOException, GeneralSecurityException {
        Path absolute = file.toAbsolutePath().normalize();
        Path part = absolute.getRoot();
        if (part == null) throw new IOException("Plugin policy must have an absolute root");
        requireProtectedLinux(part, true);
        for (int i = 0; i < absolute.getNameCount(); i++) {
            part = part.resolve(absolute.getName(i));
            try {
                requireProtectedLinux(part, i + 1 < absolute.getNameCount());
            } catch (NoSuchFileException missing) {
                // Every existing parent must already have been validated. A dangling symlink is not absent.
                return null;
            }
        }
        return parseDesktop(readLinux(absolute));
    }

    private static void requireProtectedLinux(Path path, boolean directory) throws IOException {
        var attributes = Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if ((directory ? !attributes.isDirectory() : !attributes.isRegularFile()) || attributes.isSymbolicLink()
                || ((Number) Files.getAttribute(path, "unix:uid", LinkOption.NOFOLLOW_LINKS)).longValue() != 0
                || (((Number) Files.getAttribute(path, "unix:mode", LinkOption.NOFOLLOW_LINKS)).intValue() & 0022) != 0) {
            throw new SecurityException("Plugin policy path must be administrator protected");
        }
    }

    static PluginPolicy parse(byte[] bytes) throws IOException, GeneralSecurityException { return parseServices(bytes).trust(); }
    static de.richmarkdown.plugins.PluginServicePolicy parseServices(byte[] bytes) throws IOException, GeneralSecurityException {
        var services = parseDesktop(bytes).services();
        if (services == null) throw new IOException("No central trust policy");
        return services;
    }

    static DesktopPolicy parseDesktop(byte[] bytes) throws IOException, GeneralSecurityException {
        if (bytes.length == 0 || bytes.length > 65536) throw new IOException("Invalid policy size");
        byte[] framed = ByteBuffer.allocate(bytes.length + 4).putInt(bytes.length).put(bytes).array();
        JsonObject object = JsonFrames.read(new ByteArrayInputStream(framed)).getAsJsonObject();
        JsonElement github = object.remove("allowGitHub");
        if (github != null && (!github.isJsonPrimitive() || !github.getAsJsonPrimitive().isBoolean())) {
            throw new IOException("Invalid GitHub policy");
        }
        boolean allowGitHub = github == null || github.getAsBoolean();
        if (github != null && object.size() == 0) return new DesktopPolicy(null, true, allowGitHub);
        JsonElement installation = object.remove("allowInstallation");
        if (installation != null && (!installation.isJsonPrimitive() || !installation.getAsJsonPrimitive().isBoolean())) {
            throw new IOException("Invalid installation policy");
        }
        boolean allowInstallation = installation == null || installation.getAsBoolean();
        var endpoints = new HashMap<String,Set<de.richmarkdown.plugins.PluginServicePolicy.Endpoint>>();
        JsonElement network = object.remove("http");
        if (network != null) {
            if (!network.isJsonObject() || network.getAsJsonObject().size() > 128) throw new IOException("HTTP policy budget");
            for (var entry : network.getAsJsonObject().entrySet()) {
                var rules = new HashSet<de.richmarkdown.plugins.PluginServicePolicy.Endpoint>();
                if (!entry.getValue().isJsonArray() || entry.getValue().getAsJsonArray().size() > 16) throw new IOException("HTTP endpoint budget");
                for (var rule : entry.getValue().getAsJsonArray()) rules.add(PluginV2Wire.read(rule, de.richmarkdown.plugins.PluginServicePolicy.Endpoint.class));
                endpoints.put(entry.getKey(), Set.copyOf(rules));
            }
        }
        try {
            var services = parseTrust(PluginWire.JSON.toJson(object).getBytes(java.nio.charset.StandardCharsets.UTF_8)).withExternalServices(endpoints);
            return new DesktopPolicy(services, allowInstallation, allowGitHub);
        }
        catch (IllegalArgumentException invalid) { throw new IOException("Invalid HTTP policy", invalid); }
    }
    private static PluginPolicy parseTrust(byte[] bytes) throws IOException, GeneralSecurityException {
        if (bytes.length == 0 || bytes.length > 65536) throw new IOException("Invalid policy size");
        byte[] framed = ByteBuffer.allocate(bytes.length + 4).putInt(bytes.length).put(bytes).array();
        JsonObject object = JsonFrames.read(new ByteArrayInputStream(framed)).getAsJsonObject();
        PluginWire.fields(object, "publishers", "allowedIds", "blockedIds", "permissions");
        var publishers = new HashMap<String, java.security.PublicKey>();
        JsonObject keys = object.getAsJsonObject("publishers");
        if (keys.size() > 128) throw new IOException("Too many publisher keys");
        try {
            for (var entry : keys.entrySet()) {
                if (entry.getKey().isBlank() || entry.getKey().length() > 128) throw new IOException("Invalid publisher ID");
                byte[] key = Base64.getDecoder().decode(PluginWire.string(entry.getValue()));
                publishers.put(entry.getKey(), KeyFactory.getInstance("Ed25519").generatePublic(new X509EncodedKeySpec(key)));
            }
            return new PluginPolicy(publishers, strings(object.get("allowedIds")), strings(object.get("blockedIds")),
                    strings(object.get("permissions")));
        } catch (IllegalArgumentException invalid) { throw new IOException("Invalid administrator policy", invalid); }
    }

    private static Set<String> strings(JsonElement value) throws IOException {
        var values = new HashSet<String>();
        var array = value.getAsJsonArray();
        if (array.size() > 1024) throw new IOException("Policy list too large");
        for (var entry : array) {
            String text = PluginWire.string(entry);
            if (text.isBlank() || text.length() > 128 || !values.add(text)) throw new IOException("Invalid policy list");
        }
        return Set.copyOf(values);
    }
}
