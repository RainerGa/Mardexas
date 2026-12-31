/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonParser;
import de.richmarkdown.plugins.PluginApi;
import de.richmarkdown.plugins.PluginPackages;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/** Desktop-only access to the signed official release catalog. */
public final class GitHubCatalog {
    private static final String BASE = "https://github.com/RainerGa/MardexasPlugins/releases/";
    private static final String KEY = "MCowBQYDK2VwAyEAfJuYoWxd4s57ycoVsUSS3kdHsV3t7D+iFGunKiIntI0=";
    private static final Set<String> HOSTS = Set.of("github.com", "release-assets.githubusercontent.com",
            "objects.githubusercontent.com");
    private final PolicyCheck policy;

    interface PolicyCheck {
        boolean allowed() throws IOException, GeneralSecurityException;
    }

    @FunctionalInterface
    interface Transport {
        Response send(HttpRequest request, int limit) throws IOException, InterruptedException;
    }

    record Response(int status, String location, byte[] body) { }

    /** Uses the current desktop policy for each network request. */
    public GitHubCatalog(PluginRegistry registry) { this.policy = () -> registry.refreshDesktopTrust().allowsGitHub(); }

    /** Signed release entry. */
    public record Entry(String tag, String id, String version, String name, String description,
            String permissions, int revision, String digest) {
        /** Returns whether the required API revision is available. */
        public boolean compatible() { return PluginApi.supports(2, revision); }
    }

    /** Fetches and verifies the latest stable catalog. */
    public List<Entry> list() throws IOException, GeneralSecurityException, InterruptedException {
        return parse(get("latest/download/catalog.json", 65536), get("latest/download/catalog.sig", 64));
    }

    static List<Entry> parse(byte[] bytes, byte[] signature) throws IOException, GeneralSecurityException {
        return parse(bytes, signature, publisherKey());
    }

    private static PublicKey publisherKey() throws GeneralSecurityException {
        return PluginPackages.readPublisherKey(Base64.getDecoder().decode(KEY));
    }

    static List<Entry> parse(byte[] bytes, byte[] signature, PublicKey key) throws IOException, GeneralSecurityException {
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(key);
        verifier.update(bytes);
        if (!verifier.verify(signature)) throw new SecurityException("Invalid catalog signature");
        var root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
        String tag = root.get("tag").getAsString();
        if (!tag.matches("v[0-9]+[.][0-9]+[.][0-9]+")) throw new IOException("Invalid release");
        var entries = new ArrayList<Entry>();
        var ids = new HashSet<String>();
        for (var item : root.getAsJsonArray("plugins")) {
            var value = item.getAsJsonObject();
            String id = value.get("id").getAsString();
            String version = value.get("version").getAsString();
            String hash = value.get("sha256").getAsString();
            if (!id.matches("mardexas[.][a-z0-9-]+") || !ids.add(id)
                    || !version.matches("[0-9]+[.][0-9]+[.][0-9]+") || !hash.matches("[a-f0-9]{64}")) {
                throw new IOException("Invalid catalog entry");
            }
            entries.add(new Entry(tag, id, version, value.get("name").getAsString(),
                    value.get("description").getAsString(), value.get("permissions").getAsString(),
                    value.get("revision").getAsInt(), hash));
        }
        return List.copyOf(entries);
    }

    /** Retrieves the exact signed package selected by the user. */
    public byte[] download(Entry entry) throws IOException, GeneralSecurityException, InterruptedException {
        if (!entry.compatible()) throw new IOException("Incompatible plugin");
        byte[] bytes = get("download/" + entry.tag() + "/" + entry.id() + "-" + entry.version() + ".mpx",
                16 * 1024 * 1024 + 131072);
        verifyPackage(entry, bytes, publisherKey());
        return bytes;
    }

    static void verifyPackage(Entry entry, byte[] bytes, PublicKey key) throws IOException, GeneralSecurityException {
        if (!HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)).equals(entry.digest())) {
            throw new SecurityException("Package checksum mismatch");
        }
        var manifest = PluginPackages.inspect(bytes, key).metadata().manifest();
        if (!manifest.id().equals(entry.id()) || !manifest.version().equals(entry.version())
                || !manifest.publisher().equals("mardexas")) throw new SecurityException("Package mismatch");
    }

    private byte[] get(String path, int limit) throws IOException, InterruptedException, GeneralSecurityException {
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
            return fetch(path, limit, policy, (request, maxBytes) -> {
                var handler = HttpResponse.BodyHandlers.limiting(HttpResponse.BodyHandlers.ofByteArray(), maxBytes);
                var response = client.send(request, handler);
                return new Response(response.statusCode(), response.headers().firstValue("location").orElse(null),
                        response.body());
            });
        }
    }

    static byte[] fetch(String path, int limit, PolicyCheck policy, Transport transport)
            throws IOException, InterruptedException, GeneralSecurityException {
        URI uri = URI.create(BASE + path);
        for (int hop = 0; hop < 5; hop++) {
            if (!policy.allowed()) throw new SecurityException("GitHub disabled");
            if (!"https".equals(uri.getScheme()) || !HOSTS.contains(uri.getHost()) || uri.getUserInfo() != null
                    || uri.getPort() != -1) throw new IOException("Unexpected redirect");
            var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(30)).build();
            var response = transport.send(request, limit);
            if (response.status() == 200) return response.body();
            if (!Set.of(301, 302, 303, 307, 308).contains(response.status())) {
                throw new IOException("GitHub HTTP " + response.status());
            }
            if (response.location() == null) throw new IOException("Missing redirect location");
            uri = uri.resolve(response.location());
        }
        throw new IOException("Too many redirects");
    }
}
