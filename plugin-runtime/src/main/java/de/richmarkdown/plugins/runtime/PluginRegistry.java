/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import de.richmarkdown.plugins.DocumentEdit;
import de.richmarkdown.plugins.DocumentSlice;
import de.richmarkdown.plugins.JsonFrames;
import de.richmarkdown.plugins.PluginCommand;
import de.richmarkdown.plugins.PluginContext;
import de.richmarkdown.plugins.PluginContributions;
import de.richmarkdown.plugins.PluginManifest;
import de.richmarkdown.plugins.PluginExternalServices;
import de.richmarkdown.plugins.PluginPolicy;
import de.richmarkdown.plugins.PluginSettings;
import java.io.IOException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Explicitly opt-in process registry with bounded admission, deadlines and immediate revocation. */
public final class PluginRegistry implements AutoCloseable {
    private final PluginStore store;
    private final SandboxLauncher launcher;
    private final PluginAudit audit;
    private static final java.util.concurrent.Semaphore PROCESS_SLOTS = new java.util.concurrent.Semaphore(4);
    private static final ThreadPoolExecutor WORKERS = new ThreadPoolExecutor(4, 4, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(32), r -> { var t = new Thread(r, "plugin-broker"); t.setDaemon(true); return t; });
    // Slots are retained until cleanup finishes, so at most four cleanup tasks exist globally.
    private static final ThreadPoolExecutor CLEANUP = new ThreadPoolExecutor(4, 4, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(4), r -> { var t = new Thread(r, "plugin-cleanup"); t.setDaemon(true); return t; });
    static { WORKERS.allowCoreThreadTimeOut(true); CLEANUP.allowCoreThreadTimeOut(true); }
    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        var thread = new Thread(r, "plugin-watchdog"); thread.setDaemon(true); return thread;
    });
    private final Map<String, Handle> running = new ConcurrentHashMap<>();
    private final Map<String, SharedSession> sharedSessions = new ConcurrentHashMap<>();
    private static final int SHARED_DOCUMENT_LIMIT = 64;
    private static final int DESKTOP_DOCUMENT_LIMIT = 100;
    private final Duration deadline;
    private volatile PluginPolicy policy;
    private DesktopPluginTrust desktopTrust;
    private volatile DesktopPluginTrust.Snapshot desktopSnapshot;
    private volatile boolean closed;
    private final AtomicBoolean closeRequested = new AtomicBoolean();
    private final CompletableFuture<Void> closedCleanup = new CompletableFuture<>();

    /** Creates a registry without activating any plugin. Policy must come from a protected host source. */
    public PluginRegistry(PluginStore store, PluginPolicy policy, SandboxLauncher launcher,
            PluginAudit audit, Duration deadline) {
        this.store = Objects.requireNonNull(store);
        this.policy = Objects.requireNonNull(policy);
        this.launcher = Objects.requireNonNull(launcher);
        this.audit = Objects.requireNonNull(audit);
        this.deadline = Objects.requireNonNull(deadline);
        if (deadline.compareTo(Duration.ofMillis(100)) < 0 || deadline.compareTo(Duration.ofSeconds(30)) > 0) {
            throw new IllegalArgumentException("Request deadline outside supported range");
        }
    }

    private volatile de.richmarkdown.plugins.PluginServicePolicy servicePolicy;
    private static final ThreadPoolExecutor HTTP_WORKERS = new ThreadPoolExecutor(4, 4, 10, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8), r -> { var thread = new Thread(r, "plugin-http"); thread.setDaemon(true); return thread; });
    static { HTTP_WORKERS.allowCoreThreadTimeOut(true); }
    record HttpProfile(String url, String bearer, String parameter) { }
    private final Map<String,HttpProfile> httpProfiles = new ConcurrentHashMap<>();

    /** Host-visible configuration. The credential itself stays inside the broker. */
    public record HttpEndpointConfiguration(String url, boolean credentialConfigured, String parameter) {
        public HttpEndpointConfiguration(String url, boolean credentialConfigured) {
            this(url, credentialConfigured, "");
        }
    }

    public java.util.Optional<HttpEndpointConfiguration> httpEndpointConfiguration(String id) {
        if (closed || id == null) return java.util.Optional.empty();
        var profile = httpProfiles.get(id);
        if (profile == null || !endpointAllowed(id, profile.url)) return java.util.Optional.empty();
        return java.util.Optional.of(new HttpEndpointConfiguration(profile.url, !profile.bearer.isEmpty(), profile.parameter));
    }

    /** Trusted host configuration, scoped to one plugin. Desktop profiles survive restarts. */
    public synchronized void configureHttpEndpoint(String id, String url, String bearer) {
        configureHttpEndpoint(id, url, bearer, false);
    }

    /** Retains a stored credential only when explicitly requested for the identical URL. */
    public synchronized void configureHttpEndpoint(String id, String url, String bearer, boolean keepCredential) {
        configureHttpEndpoint(id, url, bearer, keepCredential, "");
    }

    public synchronized void configureHttpEndpoint(String id, String url, String bearer, boolean keepCredential, String parameter) {
        requireOpen();
        try { refreshIfDesktop(); }
        catch (IOException | GeneralSecurityException failure) { throw new SecurityException("Trust unavailable", failure); }
        Objects.requireNonNull(bearer);
        var previous = httpProfiles.get(id);
        if (keepCredential) {
            if (previous == null || !previous.url.equals(url) || !bearer.isEmpty())
                throw new IllegalStateException("Network configuration changed");
            bearer = previous.bearer;
        }
        var profile = new HttpProfile(url, bearer, parameter);
        validateHttpProfile(profile);
        if (!endpointAllowed(id, url)) throw new SecurityException("Network endpoint denied by trust policy");
        if (desktopTrust != null || !parameter.isEmpty()) {
            try {
                var metadata = networkMetadata(id);
                validateParameter(metadata, parameter);
                if (desktopTrust != null) store.networkProfiles().write(networkOwner(metadata), profile);
            } catch (IOException | GeneralSecurityException failure) {
                throw new IllegalStateException("Network configuration could not be saved", failure);
            }
        }
        httpProfiles.compute(id, (_, old) -> profile.equals(old) ? old : profile);
    }

    private static void validateHttpProfile(HttpProfile profile) {
        String bearer = profile.bearer;
        String url = profile.url;
        if (bearer.length() > 4096 || bearer.chars().anyMatch(c -> c < 33 || c > 126))
            throw new IllegalArgumentException("Invalid bearer credential");
        new PluginExternalServices.HttpRequest("host", url, "POST", "application/json", "");
        var uri = java.net.URI.create(url);
        if (uri.getRawQuery() != null || uri.getScheme().equals("http")
                && !Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost())
                && (!bearer.isEmpty() || !privateIpv4(uri.getHost())))
            throw new IllegalArgumentException("HTTPS, loopback or unauthenticated private IPv4 endpoint required");
        if (profile.parameter.length() > 256 || profile.parameter.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid service parameter");
    }

    private de.richmarkdown.plugins.PluginPackages.VerifiedPackageDetails networkMetadata(String id) throws IOException, GeneralSecurityException {
        var current = effectivePolicy(id);
        var snapshot = desktopSnapshot;
        var metadata = snapshot == null ? store.loadPackageDetails(id, current) : store.loadPackageDetails(id, snapshot);
        if (!metadata.verified().metadata().authorize(current, current.permissions()).permissions().contains("net.http.async"))
            throw new SecurityException("Plugin does not have asynchronous network access");
        return metadata;
    }

    /** Returns signed nonsecret configuration metadata to the trusted desktop. */
    public de.richmarkdown.plugins.PluginPackageMetadata.NetworkConfiguration networkDescription(String id) {
        try {
            return networkMetadata(id).networkConfiguration();
        } catch (IOException | GeneralSecurityException failure) {
            throw new SecurityException("Network configuration unavailable", failure);
        }
    }

    /** Endpoints are offered by the host rather than supplied by plugin UI data. */
    public Set<de.richmarkdown.plugins.PluginServicePolicy.Endpoint> configuredNetworkEndpoints(String id) {
        var current = servicePolicy;
        return current == null ? Set.of() : current.http().getOrDefault(id, Set.of());
    }

    public boolean networkManaged() {
        return desktopSnapshot == null || desktopSnapshot.managed();
    }

    private final Map<String, Map<String, HttpProfile>> sessionNamedProfiles = new HashMap<>();

    private Map<String, HttpProfile> namedProfiles(String id) throws IOException, GeneralSecurityException {
        var metadata = networkMetadata(id);
        var profiles = new java.util.TreeMap<String, HttpProfile>();
        profiles.putAll(desktopTrust == null ? sessionNamedProfiles.getOrDefault(id, Map.of())
                : store.networkProfiles().readNamed(networkOwner(metadata)));
        var active = httpProfiles.get(id);
        if (active != null && !profiles.containsValue(active)) {
            String name = "Default";
            int index = 2;
            while (profiles.containsKey(name)) name = "Default " + index++;
            profiles.put(name, active);
        }
        return profiles;
    }

    /** Names and nonsecret endpoint metadata for the host profile picker. */
    public synchronized Map<String, HttpEndpointConfiguration> networkProfiles(String id) {
        try {
            var result = new java.util.TreeMap<String, HttpEndpointConfiguration>();
            namedProfiles(id).forEach((name, profile) -> {
                if (endpointAllowed(id, profile.url()))
                    result.put(name, new HttpEndpointConfiguration(profile.url(), !profile.bearer().isEmpty(), profile.parameter()));
            });
            return java.util.Collections.unmodifiableMap(result);
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalStateException("Network profiles unavailable", failure);
        }
    }

    /** Saves and activates a named profile without switching profiles while its dialog is open. */
    public synchronized void configureNamedNetworkProfile(String id, String editing, String name,
            String url, String bearer, boolean keepCredential, String parameter) {
        requireOpen();
        name = name.strip();
        if (name.isBlank() || name.length() > 80 || name.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("Invalid profile name");
        try {
            refreshIfDesktop();
            var profiles = namedProfiles(id);
            var previous = editing == null ? null : profiles.get(editing);
            if (editing != null && previous == null) throw new IllegalStateException("Network profile changed");
            if (!name.equals(editing) && profiles.containsKey(name)) throw new IllegalArgumentException("Duplicate profile name");
            if (keepCredential) {
                if (previous == null || !previous.url().equals(url) || !bearer.isEmpty())
                    throw new IllegalStateException("Network configuration changed");
                bearer = previous.bearer();
            }
            var profile = new HttpProfile(url, bearer, parameter);
            validateHttpProfile(profile);
            validateParameter(networkMetadata(id), parameter);
            if (!endpointAllowed(id, url)) throw new SecurityException("Network endpoint denied by trust policy");
            if (editing != null) profiles.remove(editing);
            profiles.put(name, profile);
            saveNamedProfiles(id, profiles);
            configureHttpEndpoint(id, url, bearer, false, parameter);
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalStateException("Network profile could not be saved", failure);
        }
    }

    /** Discovers parameter IDs from the companion model-list endpoint using only host credentials. */
    public CompletionStage<List<String>> discoverNetworkParameters(String id, String editing, String url,
            String bearer, boolean keepCredential) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                HttpProfile profile;
                String models;
                synchronized (this) {
                    requireOpen();
                    refreshIfDesktop();
                    var description = networkMetadata(id).networkConfiguration();
                    if (description == null || !description.endpointExample().endsWith("/chat/completions")
                            || !url.endsWith("/chat/completions")) throw new IllegalArgumentException("Discovery unavailable");
                    var previous = editing == null ? null : namedProfiles(id).get(editing);
                    if (keepCredential && (previous == null || !previous.url().equals(url)))
                        throw new IllegalStateException("Network configuration changed");
                    profile = new HttpProfile(url, keepCredential ? previous.bearer() : bearer, "");
                    validateHttpProfile(profile);
                    models = url.substring(0, url.length() - "/chat/completions".length()) + "/models";
                    if (!endpointAllowed(id, url) || !endpointAllowed(id, models))
                        throw new SecurityException("Discovery endpoint denied by trust policy");
                }
                var result = PluginHttpBroker.request(new PluginExternalServices.HttpRequest("host", models, "GET", "", ""),
                        Duration.ofSeconds(8), profile.bearer());
                if (result.status() < 200 || result.status() >= 300) throw new IllegalStateException("Discovery unavailable");
                var json = com.google.gson.JsonParser.parseString(new String(java.util.Base64.getDecoder().decode(result.data()),
                        java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
                var names = new java.util.TreeSet<String>();
                for (var item : json.getAsJsonArray("data")) {
                    String name = item.getAsJsonObject().get("id").getAsString();
                    if (!name.isBlank() && name.length() <= 256 && name.codePoints().noneMatch(Character::isISOControl)) names.add(name);
                }
                synchronized (this) {
                    requireOpen();
                    refreshIfDesktop();
                    if (!endpointAllowed(id, models)) throw new SecurityException("Discovery endpoint denied by trust policy");
                }
                return names.stream().limit(256).toList();
            } catch (Exception failure) {
                throw new java.util.concurrent.CompletionException(failure);
            }
        }, HTTP_WORKERS);
    }

    public synchronized void activateNetworkProfile(String id, String name) {
        try {
            var profiles = namedProfiles(id);
            var profile = profiles.get(name);
            if (profile == null) throw new IllegalArgumentException("Unknown profile");
            saveNamedProfiles(id, profiles);
            configureHttpEndpoint(id, profile.url(), profile.bearer(), false, profile.parameter());
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalStateException("Network profile unavailable", failure);
        }
    }

    public synchronized void removeNetworkProfile(String id, String name) {
        try {
            var profiles = namedProfiles(id);
            var removed = profiles.remove(name);
            if (removed != null && removed.equals(httpProfiles.get(id))) {
                if (desktopTrust != null) store.networkProfiles().clearActive(networkOwner(networkMetadata(id)));
                httpProfiles.remove(id);
            }
            saveNamedProfiles(id, profiles);
        } catch (IOException | GeneralSecurityException failure) {
            throw new IllegalStateException("Network profile could not be removed", failure);
        }
    }

    private void saveNamedProfiles(String id, Map<String, HttpProfile> profiles) throws IOException, GeneralSecurityException {
        if (profiles.size() > 32) throw new IllegalArgumentException("Network profile count");
        if (desktopTrust == null) sessionNamedProfiles.put(id, Map.copyOf(profiles));
        else store.networkProfiles().writeNamed(networkOwner(networkMetadata(id)), profiles);
    }

    private String networkOwner(de.richmarkdown.plugins.PluginPackages.VerifiedPackageDetails metadata) {
        var manifest = metadata.verified().metadata().manifest();
        return PluginSettingsStore.owner(manifest.id(), effectivePolicy(manifest.id()).publishers().get(manifest.publisher()));
    }

    private static void validateParameter(de.richmarkdown.plugins.PluginPackages.VerifiedPackageDetails metadata, String parameter) {
        if (metadata.networkConfiguration() == null ? !parameter.isEmpty() : parameter.isBlank())
            throw new IllegalArgumentException("Missing or unexpected service parameter");
    }

    private void restoreHttpProfiles() throws IOException {
        var restored = new java.util.HashMap<String, HttpProfile>();
        for (String id : store.installedIds()) {
            if (!effectivePolicy(id).permissions().contains("net.http.async")) continue;
            try {
                var metadata = networkMetadata(id);
                var profile = store.networkProfiles().read(networkOwner(metadata));
                if (profile == null) continue;
                validateHttpProfile(profile);
                validateParameter(metadata, profile.parameter);
                if (endpointAllowed(id, profile.url)) restored.put(id, profile);
            } catch (IOException | GeneralSecurityException | RuntimeException denied) {
                // Invalid or no longer authorized configurations must never be used.
            }
        }
        httpProfiles.keySet().retainAll(restored.keySet());
        restored.forEach((id, profile) -> httpProfiles.compute(id, (_, old) -> profile.equals(old) ? old : profile));
    }

    /** Only literal private IPv4 addresses are accepted over LAN HTTP; no DNS aliases or credentials. */
    private static boolean privateIpv4(String host) {
        if (host == null || !host.matches("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")) return false;
        int[] octets = java.util.Arrays.stream(host.split("\\.")).mapToInt(Integer::parseInt).toArray();
        if (java.util.Arrays.stream(octets).anyMatch(value -> value > 255)) return false;
        return octets[0] == 10 || octets[0] == 172 && octets[1] >= 16 && octets[1] <= 31
                || octets[0] == 192 && octets[1] == 168;
    }

    /** Trusted host revocation; pending responses from the previous profile are discarded. */
    public synchronized void clearHttpEndpoint(String id) {
        if (desktopTrust != null) {
            try {
                refreshIfDesktop();
                store.networkProfiles().clear(networkOwner(networkMetadata(id)));
            } catch (IOException | GeneralSecurityException failure) {
                throw new IllegalStateException("Network configuration could not be cleared", failure);
            }
        }
        httpProfiles.remove(id);
        sessionNamedProfiles.remove(id);
    }

    private boolean endpointAllowed(String id, String url) {
        var trust = effectivePolicy(id);
        if (!trust.allowedIds().contains(id) || trust.blockedIds().contains(id)
                || !trust.permissions().contains("net.http.async")) return false;
        var snapshot = desktopSnapshot;
        if (snapshot != null && !snapshot.managed()) return true;
        var endpoints = servicePolicy;
        return endpoints != null && endpoints.trust() == trust
                && endpoints.http().getOrDefault(id, Set.of()).stream()
                    .anyMatch(endpoint -> endpoint.allows(java.net.URI.create(url)));
    }

    private final Map<String,String> serviceEdges = new java.util.HashMap<>();
    /** Network endpoints require this additional administrator policy; the original constructor denies all network I/O. */
    public PluginRegistry(PluginStore store, de.richmarkdown.plugins.PluginServicePolicy policy, SandboxLauncher launcher,
            PluginAudit audit, Duration deadline) {
        this(store, policy.trust(), launcher, audit, deadline); servicePolicy = policy;
    }
    /** Creates a desktop registry that observes administrator and per-plugin user trust. */
    public PluginRegistry(PluginStore store, DesktopPluginTrust desktopTrust, SandboxLauncher launcher,
            PluginAudit audit, Duration deadline) throws IOException, GeneralSecurityException {
        this(store, new PluginPolicy(Map.of(), Set.of(), Set.of(), Set.of()), launcher, audit, deadline);
        this.desktopTrust = Objects.requireNonNull(desktopTrust);
        refreshDesktopTrust();
    }

    private PluginPolicy effectivePolicy(String id) {
        var snapshot = desktopSnapshot;
        return snapshot == null ? policy : snapshot.policy(id);
    }

    /** Reloads the trust source and revokes running plugins affected by a change or an invalid source. */
    public synchronized DesktopPluginTrust.Snapshot refreshDesktopTrust() throws IOException, GeneralSecurityException {
        requireOpen();
        if (desktopTrust == null) throw new IllegalStateException("Not a desktop trust registry");
        DesktopPluginTrust.Snapshot next;
        try { next = desktopTrust.load(); }
        catch (IOException | GeneralSecurityException | RuntimeException denied) {
            replaceDesktopSnapshot(DesktopPluginTrust.denied());
            throw denied;
        }
        replaceDesktopSnapshot(next);
        try { restoreHttpProfiles(); }
        catch (IOException failure) { httpProfiles.clear(); throw failure; }
        return next;
    }

    /** Rechecks the signed installed package and the exact personal grant under the trust lock. */
    public synchronized CompletionStage<Void> changePermissions(String id, DesktopPluginTrust.Snapshot expected,
            Set<String> selected) throws IOException, GeneralSecurityException {
        requireOpen();
        if (desktopTrust == null || expected.managed()) throw new SecurityException("Personal approval required");
        store.changePermissions(id, desktopTrust, expected, selected);
        var active = running.get(id);
        refreshDesktopTrust();
        return active == null ? CompletableFuture.completedFuture(null) : active.closeAsync();
    }

    private void replaceDesktopSnapshot(DesktopPluginTrust.Snapshot next) {
        var previous = desktopSnapshot;
        if (!next.equals(previous)) {
            servicePolicy = null;
            httpProfiles.clear();
            desktopSnapshot = next;
            if (next.managed()) {
                policy = next.central().trust();
                servicePolicy = next.central();
            }
        }
        for (Handle handle : List.copyOf(running.values())) {
            // A mode change or a new approved artifact revokes the existing process.
            if (previous == null || !next.sameArchive(handle.manifest.id(), previous)
                    || !next.policy(handle.manifest.id()).permissions().equals(previous.policy(handle.manifest.id()).permissions())) handle.stop(PluginAudit.Kind.REVOKED);
            else validateRunning(handle, previous.policy(handle.manifest.id()), next.policy(handle.manifest.id()));
        }
    }

    private de.richmarkdown.plugins.PluginPackages.VerifiedPackage loadPackage(String id, PluginPolicy current)
            throws IOException, GeneralSecurityException {
        var snapshot = desktopSnapshot;
        return snapshot == null ? store.loadPackage(id, current) : store.loadPackage(id, snapshot);
    }

    private void requireDesktopInstallation() {
        var snapshot = desktopSnapshot;
        if (snapshot != null && !snapshot.allowsInstallation()) throw new SecurityException("Plugin installation disabled by administrator");
    }

    private void refreshIfDesktop() throws IOException, GeneralSecurityException {
        if (desktopTrust != null) refreshDesktopTrust();
    }

    /** Replaces trust and endpoint policy together. Active requests recheck policy before returning results. */
    public void updateServicePolicy(de.richmarkdown.plugins.PluginServicePolicy replacement) {
        if (desktopTrust != null) throw new IllegalStateException("Desktop trust must be refreshed from its source");
        servicePolicy = null; httpProfiles.clear(); updatePolicy(replacement.trust()); servicePolicy = replacement;
    }

    /** Installs or updates offline. A running previous version is stopped before the replacement is exposed. */
    public CompletionStage<PluginManifest> install(Path archive) {
        return submit(() -> {
            byte[] bytes = PluginStore.readArchive(archive);
            synchronized (this) {
                requireOpen();
                refreshIfDesktop();
                requireDesktopInstallation();
                if (desktopSnapshot != null && !desktopSnapshot.managed()) throw new SecurityException("Explicit plugin consent required");
                PluginManifest manifest = store.install(bytes, null, policy);
                stop(manifest.id(), PluginAudit.Kind.STOPPED);
                event(manifest.id(), PluginAudit.Kind.INSTALLED);
                return manifest;
            }
        });
    }

    /** Installs exactly the bytes inspected by the desktop consent dialog. */
    public CompletionStage<PluginManifest> install(byte[] archive, String id) {
        return installPackage(archive, id, false);
    }

    /** Commits personal approval and installation together, restoring the prior grant on failure. */
    public CompletionStage<PluginManifest> installApproved(byte[] archive, String id, java.security.PublicKey key, Set<String> optional, boolean online) {
        byte[] bytes = archive.clone();
        Set<String> selected = Set.copyOf(optional);
        return submit(() -> {
            synchronized (this) {
                requireOpen();
                var previous = refreshDesktopTrust();
                if (previous.managed() || online && !previous.allowsGitHub()) throw new SecurityException("Source denied");
                var inspection = de.richmarkdown.plugins.PluginPackages.inspect(bytes, key);
                if (!inspection.metadata().manifest().id().equals(id)) throw new SecurityException("Package mismatch");
                var approved = desktopTrust.approve(bytes, inspection.publisherKey(), selected);
                PluginManifest manifest;
                try {
                    var current = desktopTrust.load();
                    if (current.managed() || online && !current.allowsGitHub()) throw new SecurityException("Source denied");
                    current.requireArchive(id, bytes);
                    manifest = store.install(bytes, id, current.policy(id));
                } catch (IOException | GeneralSecurityException | RuntimeException failure) {
                    desktopTrust.restoreApproval(id, previous, approved);
                    throw failure;
                }
                replaceDesktopSnapshot(approved);
                stop(id, PluginAudit.Kind.STOPPED);
                event(id, PluginAudit.Kind.INSTALLED);
                return manifest;
            }
        });
    }

    /** Rechecks the source policy under the installation lock. */
    public CompletionStage<PluginManifest> installGitHub(byte[] archive, String id) {
        return installPackage(archive, id, true);
    }

    private CompletionStage<PluginManifest> installPackage(byte[] archive, String id, boolean github) {
        Objects.requireNonNull(id);
        byte[] bytes = archive.clone();
        return submit(() -> {
            synchronized (this) {
                requireOpen();
                refreshIfDesktop();
                requireDesktopInstallation();
                if (github && (desktopSnapshot == null || !desktopSnapshot.allowsGitHub())) {
                    throw new SecurityException("GitHub disabled");
                }
                if (desktopSnapshot != null) desktopSnapshot.requireArchive(id, bytes);
                PluginManifest manifest = store.install(bytes, id, effectivePolicy(id));
                stop(manifest.id(), PluginAudit.Kind.STOPPED);
                event(manifest.id(), PluginAudit.Kind.INSTALLED);
                return manifest;
            }
        });
    }

    /** Starts one plugin for explicitly registered documents. The revoke hook must invalidate queued host operations. */
    public CompletionStage<Handle> start(String id, Set<String> documentIds, PluginContext context, Runnable revoke) {
        return start(id, documentIds, context, revoke, Set.of());
    }

    /** Starts a session with explicit host consent for non-document services such as settings. */
    public CompletionStage<Handle> start(String id, Set<String> documentIds, PluginContext context, Runnable revoke,
            Set<String> hostPermissions) {
        Set<String> consent = Set.copyOf(hostPermissions);
        if (!PluginManifest.supportedPermissions(2).containsAll(consent)) throw new IllegalArgumentException("Unknown host permission");
        Set<String> scope = Set.copyOf(documentIds);
        if (scope.isEmpty() || scope.size() > 64) throw new IllegalArgumentException("Document scope must contain 1 to 64 documents");
        Objects.requireNonNull(context);
        Objects.requireNonNull(revoke);
        var owned = new java.util.concurrent.atomic.AtomicReference<Handle>();
        var cancelled = new AtomicBoolean();
        CompletionStage<Handle> activation = submit(() -> {
            Handle handle;
            synchronized (this) {
                requireOpen();
                refreshIfDesktop();
                if (running.containsKey(id) || !PROCESS_SLOTS.tryAcquire()) throw new RejectedExecutionException("Plugin process limit");
                try {
                    PluginPolicy current = effectivePolicy(id);
                    var activationPackage = store.loadForActivation(id, current, desktopSnapshot);
                    var stored = activationPackage.details().verified();
                    var verified = new de.richmarkdown.plugins.PluginPackages.Verified(
                            stored.metadata().authorize(current, consent), stored.plugin().jar());
                    SandboxProcess process = launcher.launch(verified);
                    handle = new Handle(verified.manifest(), activationPackage, scope, context, revoke, process, consent,
                            PluginSettingsStore.owner(id, current.publishers().get(verified.manifest().publisher())));
                    running.put(id, handle);
                    owned.set(handle);
                } catch (Exception failure) {
                    if (!(failure instanceof SandboxCleanupException)) PROCESS_SLOTS.release();
                    throw failure;
                }
            }
            try {
                if (closed || cancelled.get()) throw new java.util.concurrent.CancellationException("Activation cancelled");
                handle.inFlight.set(true);
                JsonElement result = handle.exchange("activate", handle.capabilities());
                handle.contributions = PluginWire.contributions(result);
                if (handle.contributions == null) throw new IOException("Missing contribution description");
                if (!handle.contributions.commands().stream().map(command -> command.id()).toList()
                        .containsAll(handle.preferredShortcuts.keySet()))
                    throw new SecurityException("Shortcut for unknown command");
                if ((!handle.contributions.commands().isEmpty() && !handle.manifest.permissions().contains("commands"))
                        || (!handle.contributions.inputRules().isEmpty() && !handle.manifest.permissions().contains("input.rules"))
                        || (!handle.contributions.settings().fields().isEmpty() && !handle.manifest.permissions().contains("settings"))
                        || handle.contributions.inputRules().stream().anyMatch(rule -> !rule.pluginId().equals(id))) {
                    throw new SecurityException("Contributions exceed granted capabilities");
                }
                if (handle.manifest.permissions().contains("file.import") || handle.manifest.permissions().contains("file.export")) {
                    handle.fileFormats = PluginWire.fileFormats(handle.exchange("file.formats", null));
                    for (var format : handle.fileFormats.formats()) for (var direction : format.directions()) {
                        if (!handle.manifest.permissions().contains(direction.permission())) {
                            throw new SecurityException("File formats exceed granted capabilities");
                        }
                    }
                }
                if (java.util.Arrays.stream(de.richmarkdown.plugins.PluginRenderers.Kind.values())
                        .anyMatch(kind -> handle.manifest.permissions().contains(kind.permission()) || handle.manifest.permissions().contains(kind.permission() + ".v2"))) {
                    handle.renderers = PluginWire.renderers(handle.exchange("renderers", null));
                    for (var provider : handle.renderers.providers()) {
                        if (!handle.manifest.permissions().contains(provider.kind().permission()) && !handle.manifest.permissions().contains(provider.kind().permission() + ".v2")) {
                            throw new SecurityException("Renderers exceed granted capabilities");
                        }
                    }
                }
                if (handle.isStopped()) throw new IOException("Plugin activation revoked");
                handle.inFlight.set(false);
                event(id, PluginAudit.Kind.STARTED);
                return handle;
            } catch (Exception failure) {
                handle.stop(PluginAudit.Kind.FAILED);
                throw failure;
            }
        });
        activation.whenComplete((value, failure) -> {
            if (activation.toCompletableFuture().isCancelled()) {
                cancelled.set(true);
                Handle handle = owned.get();
                if (handle != null) handle.stop(PluginAudit.Kind.STOPPED);
            }
        });
        return activation;
    }

    /**
     * Registers one document in a shared activation of this plugin (64 documents, or
     * 100 for a desktop trust registry covering one workspace).
     * Closing a registration revokes only that document; the last registration stops the process.
     * Use a fresh document ID for every registration, including reopened documents.
     * Activation and callbacks remain globally bounded. Host contexts must recheck revocation before commit.
     */
    public CompletionStage<DocumentRegistration> registerDocument(String id, String documentId, PluginContext context,
            Runnable revoke, Set<String> hostPermissions) {
        Objects.requireNonNull(id); Objects.requireNonNull(documentId); Objects.requireNonNull(context); Objects.requireNonNull(revoke);
        if (documentId.isBlank()) throw new IllegalArgumentException("Empty document ID");
        Set<String> consent = Set.copyOf(hostPermissions);
        if (!PluginManifest.supportedPermissions(2).containsAll(consent)) throw new IllegalArgumentException("Unknown host permission");
        var result = new CompletableFuture<DocumentRegistration>();
        var owned = new java.util.concurrent.atomic.AtomicReference<DocumentRegistration>();
        submit(() -> {
            synchronized (this) {
                requireOpen();
                refreshIfDesktop();
                if (result.isCancelled()) throw new java.util.concurrent.CancellationException();
                var shared = sharedSessions.computeIfAbsent(id, ignored -> new SharedSession());
                var registration = new DocumentRegistration(shared, documentId, context, revoke, consent);
                shared.add(registration);
                owned.set(registration);
                if (shared.activation == null) {
                    shared.activation = start(id, Set.of(documentId), new ScopedPluginContext(shared.documents), shared::revokeAll, consent).toCompletableFuture();
                    shared.activation.whenComplete((handle, failure) -> {
                        if (handle != null) {
                            shared.initialize(handle);
                        } else {
                            shared.revokeAll();
                            sharedSessions.remove(id, shared);
                        }
                    });
                    shared.stopIfClosing();
                }
                return registration;
            }
        }).whenComplete((registration, admissionFailure) -> {
            if (admissionFailure != null) { result.completeExceptionally(admissionFailure); return; }
            registration.owner.activation.whenComplete((handle, failure) -> {
                if (failure != null) { registration.close(); result.completeExceptionally(failure); return; }
                try {
                    registration.owner.attach(registration, handle);
                    if (!result.complete(registration)) registration.close();
                } catch (RuntimeException denied) { registration.close(); result.completeExceptionally(denied); }
            });
            if (result.isCancelled()) registration.close();
        });
        result.whenComplete((registration, failure) -> {
            if (result.isCancelled()) { var pending = owned.get(); if (pending != null) pending.close(); }
        });
        return result;
    }

    /** A trusted host lease for one document in a shared plugin process. */
    public final class DocumentRegistration implements AutoCloseable, java.util.function.Supplier<PluginContext> {
        private final SharedSession owner;
        private final String documentId;
        private final PluginContext context;
        private final Runnable revoke;
        private final Set<String> consent;
        private final AtomicBoolean disposed = new AtomicBoolean();
        private volatile Handle handle;

        private DocumentRegistration(SharedSession owner, String documentId, PluginContext context, Runnable revoke, Set<String> consent) {
            this.owner = owner; this.documentId = documentId; this.context = context; this.revoke = revoke; this.consent = consent;
        }
        /** Shared process handle; explicitly closing it revokes all of its documents. */
        public Handle handle() { return handle; }
        /** Whether this document has been revoked, independently of its shared process. */
        public boolean isClosed() { return disposed.get(); }
        /** Scoped host context; plugin code never receives this registration. */
        @Override public PluginContext get() {
            if (disposed.get()) throw new IllegalStateException("Document registration closed");
            return context;
        }
        /** Stops admission for this document only, retaining its newest pending lifecycle event. */
        public void pause() { synchronized (owner) { get(); handle.pausedDocuments.add(documentId); } }
        /** Resumes this document without resuming other paused documents. */
        public void resume() {
            synchronized (owner) { get(); handle.pausedDocuments.remove(documentId); }
            handle.scheduleEvents();
        }
        /** Whether this document is paused locally or the whole process has been paused. */
        public boolean isPaused() {
            synchronized (owner) { get(); return handle.paused || handle.pausedDocuments.contains(documentId); }
        }
        /** Revokes queued host work immediately. Never waits for process cleanup. */
        @Override public void close() {
            if (!disposed.compareAndSet(false, true)) return;
            Handle active = owner.detach(this);
            try { revoke.run(); }
            catch (RuntimeException ignored) { /* Host notifications cannot retain document access. */ }
            if (active != null) active.closeAsync(); else owner.stopIfClosing();
        }
    }

    private final class SharedSession {
        private final Map<String, DocumentRegistration> documents = new ConcurrentHashMap<>();
        private volatile CompletableFuture<Handle> activation;
        private Handle handle;
        private boolean closing;
        synchronized void add(DocumentRegistration registration) {
            int limit = desktopTrust == null ? SHARED_DOCUMENT_LIMIT : DESKTOP_DOCUMENT_LIMIT;
            if (closing || documents.size() >= limit || documents.containsKey(registration.documentId)) {
                throw new RejectedExecutionException("Plugin document scope full, duplicate or stopping");
            }
            documents.put(registration.documentId, registration);
        }
        void initialize(Handle activated) {
            boolean stop;
            synchronized (this) { handle = activated; activated.sharedSession = this; stop = closing || documents.isEmpty(); }
            if (stop) activated.closeAsync();
        }
        void attach(DocumentRegistration registration, Handle activated) {
            synchronized (this) {
                if (closing || activated.isStopped() || documents.get(registration.documentId) != registration || registration.disposed.get()) {
                    throw new IllegalStateException("Document activation revoked");
                }
                handle = activated; activated.sharedSession = this;
                activated.documentIds.add(registration.documentId);
                registration.handle = activated;
            }
        }
        synchronized Handle detach(DocumentRegistration registration) {
            documents.remove(registration.documentId, registration);
            if (handle != null) handle.removeDocument(registration.documentId);
            if (!documents.isEmpty()) return null;
            closing = true;
            return handle;
        }
        void revokeAll() {
            List<DocumentRegistration> registrations;
            synchronized (this) { closing = true; registrations = List.copyOf(documents.values()); }
            for (var registration : registrations) registration.close();
        }
        boolean settingsAllowed(String documentId) {
            if (documentId == null) return documents.values().stream().anyMatch(registration -> !registration.disposed.get() && registration.consent.contains("settings"));
            var registration = documents.get(documentId);
            return registration != null && !registration.disposed.get() && registration.consent.contains("settings");
        }
        void stopIfClosing() {
            Handle active;
            CompletableFuture<Handle> starting;
            synchronized (this) { if (!closing) return; active = handle; starting = activation; }
            if (active != null) active.closeAsync(); else if (starting != null) starting.cancel(false);
        }
    }

    /** Atomically replaces trust decisions and stops sessions whose package or publisher is no longer authorized. */
    public synchronized void updatePolicy(PluginPolicy replacement) {
        requireOpen();
        if (desktopTrust != null) throw new IllegalStateException("Desktop trust must be refreshed from its source");
        PluginPolicy previous = policy;
        policy = Objects.requireNonNull(replacement);
        for (Handle handle : List.copyOf(running.values())) validateRunning(handle, previous, replacement);
    }

    private void validateRunning(Handle handle, PluginPolicy previous, PluginPolicy replacement) {
        try {
            replacement.authorize(handle.manifest);
            if (!Objects.equals(previous.publishers().get(handle.manifest.publisher()),
                    replacement.publishers().get(handle.manifest.publisher()))) {
                throw new SecurityException("Publisher key replaced");
            }
            // A publisher key replacement revokes even when the publisher name is unchanged.
            loadPackage(handle.manifest.id(), replacement);
        } catch (IOException | GeneralSecurityException | RuntimeException denied) { handle.stop(PluginAudit.Kind.REVOKED); }
    }

    /** Stops a plugin and removes its package. */
    public CompletionStage<Void> uninstall(String id) {
        return submit(() -> {
            synchronized (this) {
                requireOpen(); stop(id, PluginAudit.Kind.STOPPED);
                if (desktopTrust != null && httpProfiles.containsKey(id)) clearHttpEndpoint(id);
                store.remove(id); httpProfiles.remove(id); sessionNamedProfiles.remove(id);
            }
            return null;
        });
    }

    /** Host-side handle. Plugin code never receives this object. */
    /** Caller holds the edge lock; validate the proposed edge without changing live state. */
    static void checkServiceChain(Map<String,String> edges, String caller, String target) {
        if (edges.containsKey(caller)) throw new SecurityException("Service busy");
        var proposed = new java.util.HashMap<>(edges);
        proposed.put(caller, target);
        for (String start : proposed.keySet()) {
            var visited = new java.util.HashSet<String>();
            String cursor = start;
            int depth = 0;
            while (proposed.containsKey(cursor)) {
                if (!visited.add(cursor) || ++depth > 4) throw new SecurityException("Service cycle or depth budget");
                cursor = proposed.get(cursor);
            }
        }
    }

    public final class Handle implements AutoCloseable {
        private final PluginManifest manifest;
        private final SessionMemory memory = new SessionMemory();
        private final java.util.concurrent.atomic.AtomicLong generation = new java.util.concurrent.atomic.AtomicLong();
        private final Set<String> documentIds = ConcurrentHashMap.newKeySet();
        private final Set<String> pausedDocuments = ConcurrentHashMap.newKeySet();
        private volatile SharedSession sharedSession;
        private String operationDocument;
        private final Map<String,Integer> hookTimeouts = new ConcurrentHashMap<>();
        private long operationExpires;
        private volatile de.richmarkdown.plugins.PluginExternalServices.Registration advertisedServices;
        private final Map<String, java.util.concurrent.FutureTask<Void>> httpJobs = new ConcurrentHashMap<>();
        private long httpWindow;
        private int httpCount;
        private long asyncHttpWindow;
        private int asyncHttpCount;
        private boolean serviceAllowed(String id, String permission) {
            if (closed || stopped.get() || !documentIds.contains(id) || !manifest.permissions().contains(permission)) return false;
            var shared = sharedSession;
            if (shared == null) return hostPermissions.contains(permission);
            var lease = shared.documents.get(id);
            return lease != null && !lease.disposed.get() && lease.consent.contains(permission);
        }
        private boolean httpAllowed(String document, HttpProfile profile) {
            return serviceAllowed(document, "net.http.async") && httpProfiles.get(manifest.id()) == profile
                    && endpointAllowed(manifest.id(), profile.url);
        }

        private HttpProfile configuredProfile;
        private String configuredGeneration = "";

        private PluginExternalServices.HttpConfiguration configurationDetails() {
            var profile = httpProfiles.get(manifest.id());
            if (profile == null || !endpointAllowed(manifest.id(), profile.url())) {
                configuredProfile = null;
                configuredGeneration = "";
                return new PluginExternalServices.HttpConfiguration("", "");
            }
            if (configuredProfile != profile) {
                configuredProfile = profile;
                configuredGeneration = java.util.UUID.randomUUID().toString();
            }
            return new PluginExternalServices.HttpConfiguration(profile.parameter(), configuredGeneration);
        }

        private void submitHttp(PluginExternalServices.AsyncHttpRequest request, String generation) {
            var profile = httpProfiles.get(manifest.id());
            if (profile == null || !request.documentId().equals(operationDocument) || !httpAllowed(request.documentId(), profile))
                throw new SecurityException("No approved network endpoint");
            if (generation != null && (!generation.equals(configuredGeneration) || configuredProfile != profile))
                throw new SecurityException("Network configuration changed");
            if (httpJobs.size() >= 4) throw new IllegalStateException("HTTP job budget exceeded");
            long now = System.nanoTime();
            if (now - asyncHttpWindow >= TimeUnit.MINUTES.toNanos(1)) { asyncHttpWindow = now; asyncHttpCount = 0; }
            if (++asyncHttpCount > 60) throw new SecurityException("HTTP rate budget");
            String key = request.documentId() + ":" + request.requestId();
            var job = new java.util.concurrent.FutureTask<Void>(() -> {
                PluginExternalServices.AsyncHttpResult result;
                try {
                    refreshIfDesktop();
                    if (!httpAllowed(request.documentId(), profile)) throw new SecurityException("Network endpoint revoked");
                    var http = new PluginExternalServices.HttpRequest(request.documentId(), profile.url, "POST",
                            "application/json", request.data());
                    var response = PluginHttpBroker.request(http, Duration.ofSeconds(180), profile.bearer);
                    refreshIfDesktop();
                    result = new PluginExternalServices.AsyncHttpResult(request.documentId(), request.requestId(), response, "");
                } catch (Exception failure) {
                    result = new PluginExternalServices.AsyncHttpResult(request.documentId(), request.requestId(), null, PluginHttpBroker.diagnostic(failure));
                }
                deliverHttp(key, profile, result, System.nanoTime() + TimeUnit.SECONDS.toNanos(30));
                return null;
            });
            if (httpJobs.putIfAbsent(key, job) != null) throw new IllegalArgumentException("Duplicate HTTP request");
            try { HTTP_WORKERS.execute(job); }
            catch (RuntimeException failure) { httpJobs.remove(key, job); throw failure; }
        }

        private void cancelHttp(String document, String request) {
            var job = httpJobs.remove(document + ":" + request);
            if (job != null) job.cancel(true);
        }

        private void deliverHttp(String key, HttpProfile profile, PluginExternalServices.AsyncHttpResult result, long until) {
            if (!httpJobs.containsKey(key) || !serviceAllowed(result.documentId(), "net.http.async") || System.nanoTime() >= until) {
                httpJobs.remove(key);
                return;
            }
            var delivery = httpAllowed(result.documentId(), profile) ? result :
                    new PluginExternalServices.AsyncHttpResult(result.documentId(), result.requestId(), null, "HTTP endpoint revoked");
            v2Callback("net.http.result", result.documentId(), "net.http.async", delivery).whenComplete((_, error) -> {
                if (error instanceof RejectedExecutionException && !stopped.get()) {
                    try { watchdog.schedule(() -> deliverHttp(key, profile, result, until), 100, TimeUnit.MILLISECONDS); }
                    catch (RejectedExecutionException closed) { httpJobs.remove(key); }
                } else httpJobs.remove(key);
            });
        }

        private de.richmarkdown.plugins.PluginExternalServices.Reply callService(de.richmarkdown.plugins.PluginExternalServices.Call request) throws Exception {
            if (!serviceAllowed(request.documentId(), "ipc.services")) throw new SecurityException("Service consent denied");
            Handle target = running.get(request.pluginId());
            var advertised = target == null ? null : target.advertisedServices;
            if (advertised == null || !advertised.services().contains(request.serviceId()) || !target.serviceAllowed(advertised.documentId(), "ipc.services")) throw new SecurityException("Service unavailable");
            synchronized (serviceEdges) {
                checkServiceChain(serviceEdges, manifest.id(), request.pluginId());
                serviceEdges.put(manifest.id(), request.pluginId());
            }
            try {
                var invocation = new de.richmarkdown.plugins.PluginExternalServices.Invocation(advertised.documentId(), manifest.id(), request.serviceId(), request.values());
                var pending = target.v2Callback("service.call", advertised.documentId(), "ipc.services", invocation).toCompletableFuture();
                JsonElement result;
                try { result = pending.get(Math.min(2000L, deadline.toMillis()), TimeUnit.MILLISECONDS); }
                catch (java.util.concurrent.TimeoutException expired) { target.stop(PluginAudit.Kind.TIMED_OUT); throw expired; }
                if (!serviceAllowed(request.documentId(), "ipc.services") || !target.serviceAllowed(advertised.documentId(), "ipc.services")
                        || target.advertisedServices != advertised || running.get(request.pluginId()) != target) throw new SecurityException("Service revoked");
                return PluginV2Wire.read(result, de.richmarkdown.plugins.PluginExternalServices.Reply.class);
            } finally { synchronized (serviceEdges) { serviceEdges.remove(manifest.id()); } }
        }
        private boolean dataOnlyRendering;
        private final PluginContext context;
        private final Runnable revoke;
        private volatile SandboxProcess process;
        private final Object processLifecycle = new Object();
        private final Set<String> hostPermissions;
        private final String settingsOwner;
        private final AtomicBoolean settingsPending = new AtomicBoolean();
        private final PluginSettingsWriteBudget settingsWrites = new PluginSettingsWriteBudget();
        private final AtomicBoolean stopped = new AtomicBoolean();
        private final AtomicBoolean inFlight = new AtomicBoolean();
        private final CompletableFuture<Void> terminated = new CompletableFuture<>();
        private volatile PluginContributions contributions;
        private volatile de.richmarkdown.plugins.PluginFileFormats.Catalog fileFormats =
                new de.richmarkdown.plugins.PluginFileFormats.Catalog(List.of());
        private volatile de.richmarkdown.plugins.PluginRenderers.Catalog renderers =
                new de.richmarkdown.plugins.PluginRenderers.Catalog(List.of());
        private final Map<String, de.richmarkdown.plugins.DocumentEvent> pendingEvents = new java.util.LinkedHashMap<>();
        private final AtomicBoolean eventScheduled = new AtomicBoolean();
        private volatile boolean paused;
        private long requests;
        private long serviceRequests;

        private final int minimumApiRevision;

        private final Map<String, String> preferredShortcuts;
        public Map<String, String> preferredShortcuts() { return Map.copyOf(preferredShortcuts); }

        private Handle(PluginManifest manifest, de.richmarkdown.plugins.PluginPackages.ActivationPackage activation, Set<String> documentIds, PluginContext context,
                Runnable revoke, SandboxProcess process, Set<String> hostPermissions, String settingsOwner) {
            this.manifest = manifest;
            this.minimumApiRevision = activation.minimumApiRevision();
            this.preferredShortcuts = activation.preferredShortcuts();
            this.documentIds.addAll(documentIds);
            this.context = context;
            this.revoke = revoke;
            this.process = process;
            this.hostPermissions = hostPermissions;
            this.settingsOwner = settingsOwner;
        }

        /** Verified metadata suitable for attribution in host-owned UI. */
        public PluginManifest manifest() { return manifest; }
        /** Negotiated v2 session grants; null for an unchanged v1 activation. */
        public de.richmarkdown.plugins.HostCapabilities capabilities() {
            if (manifest.apiVersion() == 1) return null;
            var effective = new java.util.HashSet<>(manifest.permissions());
            effective.retainAll(hostPermissions);
            return new de.richmarkdown.plugins.HostCapabilities(2, de.richmarkdown.plugins.PluginApi.V2_REVISION,
                    effective, de.richmarkdown.plugins.ChunkedJsonFrames.MAX_MESSAGE_BYTES);
        }

        private void writeFrame(JsonElement frame) throws IOException {
            if (manifest.apiVersion() == 2) de.richmarkdown.plugins.ChunkedJsonFrames.write(process.output(), frame,
                    de.richmarkdown.plugins.ChunkedJsonFrames.MAX_MESSAGE_BYTES);
            else JsonFrames.write(process.output(), frame);
        }

        private JsonElement readFrame() throws IOException {
            return manifest.apiVersion() == 2 ? de.richmarkdown.plugins.ChunkedJsonFrames.read(process.input(),
                    de.richmarkdown.plugins.ChunkedJsonFrames.MAX_MESSAGE_BYTES) : JsonFrames.read(process.input());
        }

        /**
         * Explicitly replaces an idle v2 runner without replacing document registrations or host UI handles.
         * Rejects the request while an asynchronous HTTP result is outstanding.
         * Re-verifies signed bytes and policy. Changed contribution catalogs fail closed.
         */
        public CompletionStage<Void> restart() {
            if (manifest.apiVersion() != 2) return CompletableFuture.failedFuture(
                    new UnsupportedOperationException("Runner recycling requires API v2"));
            if (stopped.get() || closed || !inFlight.compareAndSet(false, true)) return CompletableFuture.failedFuture(
                    new RejectedExecutionException("Plugin stopped or busy"));
            // Acquire the callback slot first so no new HTTP job can race this check.
            if (!httpJobs.isEmpty()) {
                inFlight.set(false);
                return CompletableFuture.failedFuture(new RejectedExecutionException("HTTP delivery pending"));
            }
            CompletionStage<Void> result = submit(() -> {
                try {
                    refreshIfDesktop();
                    synchronized (processLifecycle) {
                        if (stopped.get() || closed) throw new IOException("Plugin revoked");
                        var current = effectivePolicy(manifest.id());
                        var activationPackage = store.loadForActivation(manifest.id(), current, desktopSnapshot);
                        if (minimumApiRevision != activationPackage.minimumApiRevision()
                                || !preferredShortcuts.equals(activationPackage.preferredShortcuts()))
                            throw new SecurityException("Contract revision changed");
                        var stored = activationPackage.details().verified();
                        var authorized = stored.metadata().authorize(current, hostPermissions);
                        if (!manifest.equals(authorized)) throw new SecurityException("Session grants changed");
                        process.close();
                        process = launcher.launch(new de.richmarkdown.plugins.PluginPackages.Verified(authorized, stored.plugin().jar()));
                    }
                    if (stopped.get() || closed) throw new IOException("Plugin revoked");
                    requests = 0; serviceRequests = 0;
                    if (!contributions.equals(PluginWire.contributions(exchange("activate", capabilities())))) {
                        throw new IOException("Contributions changed during recycling");
                    }
                    if ((manifest.permissions().contains("file.import") || manifest.permissions().contains("file.export"))
                            && !fileFormats.equals(PluginWire.fileFormats(exchange("file.formats", null)))) {
                        throw new IOException("File formats changed during recycling");
                    }
                    if (java.util.Arrays.stream(de.richmarkdown.plugins.PluginRenderers.Kind.values())
                            .anyMatch(kind -> manifest.permissions().contains(kind.permission()) || manifest.permissions().contains(kind.permission() + ".v2"))
                            && !renderers.equals(PluginWire.renderers(exchange("renderers", null)))) {
                        throw new IOException("Renderers changed during recycling");
                    }
                    generation.incrementAndGet();
                    return null;
                } catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                finally { inFlight.set(false); }
            });
            result.whenComplete((value, failure) -> {
                if (failure != null) inFlight.set(false);
                if (result.toCompletableFuture().isCancelled()) stop(PluginAudit.Kind.STOPPED);
            });
            return result;
        }

        /** Validated bounded declarative descriptions. */
        public PluginContributions contributions() { return contributions; }
        /** Validated data-only formats; host consent is still checked for every conversion. */
        public de.richmarkdown.plugins.PluginFileFormats.Catalog fileFormats() { return fileFormats; }

        /** Validated rendering providers; every invocation still needs document-specific host consent. */
        public de.richmarkdown.plugins.PluginRenderers.Catalog renderers() { return renderers; }

        /** Rich v2 output is independently permissioned and retains the data-only renderer boundary. */
        public CompletionStage<de.richmarkdown.plugins.PluginRenderersV2.Result> renderV2(de.richmarkdown.plugins.PluginRenderersV2.Request request) {
            if (!serviceAllowed(request.documentId(), request.requiredPermission()) || !serviceAllowed(request.documentId(), "document.read")
                    || renderers.providers().stream().noneMatch(provider -> provider.id().equals(request.providerId()) && provider.kind() == request.kind()))
                return CompletableFuture.failedFuture(new SecurityException("V2 renderer denied"));
            return v2Callback("render.v2", request.documentId(), request.requiredPermission(), request).thenApply(value -> {
                if (!serviceAllowed(request.documentId(), request.requiredPermission()) || !serviceAllowed(request.documentId(), "document.read")) throw new SecurityException("Renderer revoked");
                try { return PluginV2Wire.read(value, de.richmarkdown.plugins.PluginRenderersV2.Result.class); }
                catch (java.io.IOException invalid) { throw new java.util.concurrent.CompletionException(invalid); }
            });
        }
        public CompletionStage<Void> previewEvent(de.richmarkdown.plugins.UiEvent event) {
            if (!serviceAllowed(event.documentId(), "preview.render.v2")) return CompletableFuture.failedFuture(new SecurityException("Preview revoked"));
            return v2Callback("ui.event", event.documentId(), "preview.render.v2", event).thenApply(value -> null);
        }

        /** Runs an explicit render request on the bounded broker worker, never on a key dispatch path. */
        public CompletionStage<de.richmarkdown.plugins.PluginRenderers.Result> render(
                de.richmarkdown.plugins.PluginRenderers.Request request) {
            return renderOperation(request, false, value -> PluginWire.renderResult(value));
        }

        /** Rich providers require independent document consent; old providers retain their original wire contract. */
        public CompletionStage<de.richmarkdown.plugins.PluginDocument.Result> renderDocument(
                de.richmarkdown.plugins.PluginRenderers.Request request) {
            if (!manifest.permissions().contains(de.richmarkdown.plugins.PluginDocument.PERMISSION)) {
                var pending = render(request).toCompletableFuture();
                var result = new CompletableFuture<de.richmarkdown.plugins.PluginDocument.Result>();
                pending.whenComplete((content, failure) -> {
                    if (failure != null) result.completeExceptionally(failure);
                    else {
                        try { result.complete(de.richmarkdown.plugins.PluginDocument.from(content)); }
                        catch (RuntimeException invalid) { result.completeExceptionally(invalid); }
                    }
                });
                result.whenComplete((content, failure) -> { if (result.isCancelled()) pending.cancel(false); });
                return result;
            }
            return renderOperation(request, true, value -> PluginWire.documentResult(value));
        }

        @FunctionalInterface private interface Decoder<T> { T decode(JsonElement value) throws IOException; }

        private <T> CompletionStage<T> renderOperation(de.richmarkdown.plugins.PluginRenderers.Request request,
                boolean rich, Decoder<T> decode) {
            Objects.requireNonNull(request);
            var shared = sharedSession;
            var lease = shared == null ? null : shared.documents.get(request.documentId());
            java.util.function.BooleanSupplier allowed = () -> {
                if (closed || stopped.get() || !documentIds.contains(request.documentId())) return false;
                Set<String> consent = hostPermissions;
                if (shared != null) {
                    if (lease == null || lease.disposed.get() || shared.documents.get(request.documentId()) != lease) return false;
                    consent = lease.consent;
                }
                var required = rich ? Set.of(request.kind().permission(), "document.read", de.richmarkdown.plugins.PluginDocument.PERMISSION)
                        : Set.of(request.kind().permission(), "document.read");
                return consent.containsAll(required) && manifest.permissions().containsAll(required);
            };
            if (!allowed.getAsBoolean() || renderers.providers().stream().noneMatch(provider ->
                    provider.id().equals(request.providerId()) && provider.kind() == request.kind())) {
                return CompletableFuture.failedFuture(new SecurityException("Renderer outside granted scope"));
            }
            if (paused || pausedDocuments.contains(request.documentId()) || !inFlight.compareAndSet(false, true)) {
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            }
            CompletionStage<T> result = submit(() -> {
                try {
                    if (!allowed.getAsBoolean() || paused || pausedDocuments.contains(request.documentId())) throw new InvocationFailure();
                    var content = decode.decode(exchange(rich ? "render.document" : "render", request));
                    if (!allowed.getAsBoolean()) throw new InvocationFailure();
                    return content;
                } catch (InvocationFailure failure) {
                    if (allowed.getAsBoolean()) stop(PluginAudit.Kind.FAILED);
                    throw failure;
                } catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                finally { inFlight.set(false); }
            });
            result.whenComplete((value, failure) -> {
                if (result.toCompletableFuture().isCancelled()) stop(PluginAudit.Kind.STOPPED);
                if (failure != null) inFlight.set(false);
            });
            return result;
        }

        /** Runs an explicitly selected text conversion under the same deadline and admission limits as commands. */
        public CompletionStage<de.richmarkdown.plugins.PluginFileFormats.Content> convertFile(
                de.richmarkdown.plugins.PluginFileFormats.Request request) {
            return fileOperation(request, request, Set.of(), "file.convert", value -> PluginWire.fileContent(value));
        }

        /** Explicit revision 4 binary conversion, with the original format catalog and separate rich consent. */
        public CompletionStage<de.richmarkdown.plugins.PluginBinaryFiles.Content> convertBinaryFile(
                de.richmarkdown.plugins.PluginBinaryFiles.Request request) {
            Objects.requireNonNull(request);
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(request.documentId(), request.formatId(), request.direction(), "");
            return fileOperation(scope, request, Set.of(de.richmarkdown.plugins.PluginDocument.PERMISSION), "file.binary", value -> {
                var content = PluginWire.binaryContent(value); content.validateDirection(request.direction()); return content;
            });
        }

        /** Revision 5 export of a bounded immutable stored model, with exact document-lease consent. */
        public CompletionStage<de.richmarkdown.plugins.PluginModelExport.Content> exportModel(
                de.richmarkdown.plugins.PluginModelExport.Request request) {
            Objects.requireNonNull(request);
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(request.documentId(), request.formatId(),
                    de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
            return fileOperation(scope, request, Set.of(de.richmarkdown.plugins.PluginModelExport.PERMISSION), "file.model", PluginWire::modelContent);
        }

        /** Revision 6 export, requiring both model and stored-field grants on the exact document lease. */
        public CompletionStage<de.richmarkdown.plugins.PluginModelExport.Content> exportFieldModel(
                de.richmarkdown.plugins.PluginFieldModelExport.Request request) {
            Objects.requireNonNull(request);
            var source = request.source();
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(source.documentId(), source.formatId(),
                    de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
            return fileOperation(scope, request, Set.of(de.richmarkdown.plugins.PluginModelExport.PERMISSION,
                    de.richmarkdown.plugins.PluginFieldModelExport.PERMISSION), "file.model.fields", PluginWire::modelContent);
        }

        /** Revision 7 model/asset export. Resource services are confined to this exact operation. */
        public CompletionStage<de.richmarkdown.plugins.PluginModelExport.Content> exportResources(
                de.richmarkdown.plugins.PluginResources.Export request) {
            Objects.requireNonNull(request);
            var source = request.source().source();
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(source.documentId(), source.formatId(),
                    de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
            return fileOperation(scope, request, Set.of("content.model", "content.fields", "content.resources"),
                    "file.resources", PluginWire::modelContent);
        }

        /** Revision 8: bounded sequential output, independently granted on the exact document lease. */
        public CompletionStage<de.richmarkdown.plugins.PluginStreamExport.Result> exportStream(
                de.richmarkdown.plugins.PluginResources.Export request) {
            Objects.requireNonNull(request);
            var source = request.source().source();
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(source.documentId(), source.formatId(),
                    de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
            return fileOperation(scope, request, Set.of("content.model", "content.fields", "content.resources", "file.stream"),
                    "file.stream", PluginResourceWire::result);
        }

        /** Revision 10: bounded immutable stored-model source, assets and streamed output on one lease. */
        public CompletionStage<de.richmarkdown.plugins.PluginStreamExport.Result> exportSource(
                de.richmarkdown.plugins.PluginSourceExport.Export request) {
            Objects.requireNonNull(request);
            var scope = new de.richmarkdown.plugins.PluginFileFormats.Request(request.documentId(), request.formatId(),
                    de.richmarkdown.plugins.PluginFileFormats.Direction.EXPORT, "");
            return fileOperation(scope, request, Set.of("content.model", "content.fields", "content.resources", "file.stream", "content.source"),
                    "file.source", PluginResourceWire::result);
        }

        private <T> CompletionStage<T> fileOperation(de.richmarkdown.plugins.PluginFileFormats.Request request,
                Object payload, Set<String> extraPermissions, String method, Decoder<T> decode) {
            Objects.requireNonNull(request);
            var shared = sharedSession;
            var lease = shared == null ? null : shared.documents.get(request.documentId());
            java.util.function.BooleanSupplier allowed = () -> {
                if (closed || stopped.get() || !documentIds.contains(request.documentId())) return false;
                Set<String> consent = hostPermissions;
                if (shared != null) {
                    if (lease == null || lease.disposed.get() || shared.documents.get(request.documentId()) != lease) return false;
                    consent = lease.consent;
                }
                String action = request.direction().permission();
                String document = request.direction() == de.richmarkdown.plugins.PluginFileFormats.Direction.IMPORT
                        ? "document.edit" : "document.read";
                var required = new java.util.HashSet<>(extraPermissions); required.add(action); required.add(document);
                return consent.containsAll(required) && manifest.permissions().containsAll(required);
            };
            if (!allowed.getAsBoolean() || fileFormats.formats().stream().noneMatch(format ->
                    format.id().equals(request.formatId()) && format.directions().contains(request.direction()))) {
                return CompletableFuture.failedFuture(new SecurityException("File conversion outside granted scope"));
            }
            if (paused || pausedDocuments.contains(request.documentId()) || !inFlight.compareAndSet(false, true)) {
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            }
            CompletionStage<T> result = submit(() -> {
                try {
                    if (!allowed.getAsBoolean() || paused || pausedDocuments.contains(request.documentId())) throw new InvocationFailure();
                    var content = decode.decode(exchange(method, payload, allowed));
                    if (!allowed.getAsBoolean()) throw new InvocationFailure();
                    return content;
                } catch (InvocationFailure failure) {
                    if (allowed.getAsBoolean()) stop(PluginAudit.Kind.FAILED);
                    throw failure;
                } catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                finally { inFlight.set(false); }
            });
            result.whenComplete((value, failure) -> {
                if (result.toCompletableFuture().isCancelled()) stop(PluginAudit.Kind.STOPPED);
                if (failure != null) inFlight.set(false);
            });
            return result;
        }
        /** Whether a command, lifecycle callback or activation currently owns the broker operation slot. */
        public boolean isBusy() { return inFlight.get(); }
        /** Whether the registry has revoked or closed this process. */
        public boolean isStopped() { return stopped.get(); }

        /** Reads settings off the caller's thread. No plugin callback is involved. */
        public CompletionStage<PluginSettings.Snapshot> readSettings() {
            return settingsOperation(this::readStoredSettings);
        }

        /** Saves a host-owned settings form using the same schema and revision checks as plugin requests. */
        public CompletionStage<PluginSettings.Snapshot> writeSettings(PluginSettings.Update update) {
            Objects.requireNonNull(update);
            return settingsOperation(() -> writeStoredSettings(update));
        }

        private CompletionStage<PluginSettings.Snapshot> settingsOperation(java.util.concurrent.Callable<PluginSettings.Snapshot> action) {
            if (!settingsPending.compareAndSet(false, true)) return CompletableFuture.failedFuture(new RejectedExecutionException("Settings busy"));
            // Publish completion only after releasing admission, so chained read/write calls are accepted.
            // Keep cleanup independent of cancellation of the caller's returned future.
            var result = new CompletableFuture<PluginSettings.Snapshot>();
            submit(action).whenComplete((value, failure) -> {
                settingsPending.set(false);
                if (failure == null) result.complete(value); else result.completeExceptionally(failure);
            });
            return result;
        }

        private PluginSettings.Schema settingsSchema() {
            if (closed || stopped.get() || contributions == null || !manifest.permissions().contains("settings")
                    || (sharedSession == null ? !hostPermissions.contains("settings") : !sharedSession.settingsAllowed(null))) throw new SecurityException("Settings not authorized");
            return contributions.settings();
        }

        private PluginSettings.Snapshot readStoredSettings() throws IOException {
            return store.settings().read(settingsOwner, settingsSchema());
        }

        private PluginSettings.Snapshot writeStoredSettings(PluginSettings.Update update) throws IOException {
            return writeStoredSettings(update, () -> sharedSession == null
                    ? hostPermissions.contains("settings") : sharedSession.settingsAllowed(null));
        }

        private PluginSettings.Snapshot writeStoredSettings(PluginSettings.Update update,
                java.util.function.BooleanSupplier scopeAllowed) throws IOException {
            var schema = settingsSchema();
            schema.validate(update.values());
            settingsWrites.acquire();
            return store.settings().write(settingsOwner, schema, update, () -> !closed && !stopped.get() && scopeAllowed.getAsBoolean());
        }

        /** Rejects overlapping requests instead of accumulating per-plugin work. */
        public CompletionStage<Void> execute(PluginCommand command) {
            Objects.requireNonNull(command);
            if (!documentIds.contains(command.documentId()) || contributions == null
                    || contributions.commands().stream().noneMatch(c -> c.id().equals(command.id()))) {
                return CompletableFuture.failedFuture(new SecurityException("Command outside registered scope"));
            }
            if (stopped.get() || paused || pausedDocuments.contains(command.documentId()) || !inFlight.compareAndSet(false, true)) {
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            }
            CompletionStage<Void> result = submit(() -> {
                try {
                    if (!documentIds.contains(command.documentId())) throw new InvocationFailure();
                    exchange("execute", command); return null;
                }
                catch (InvocationFailure failure) {
                    if (documentIds.contains(command.documentId())) stop(PluginAudit.Kind.FAILED);
                    throw failure;
                }
                catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                finally { inFlight.set(false); }
            });
            result.whenComplete((value, failure) -> {
                if (result.toCompletableFuture().isCancelled()) stop(PluginAudit.Kind.STOPPED);
                if (failure != null) inFlight.set(false);
            });
            return result;
        }

        /** Dispatches a host-confirmed widget click using the same bounded admission as commands. */
        public CompletionStage<Void> widgetAction(de.richmarkdown.plugins.WidgetActionEvent event) {
            Objects.requireNonNull(event);
            if (manifest.apiVersion() != 2 || !manifest.permissions().contains("editor.widgets")
                    || !documentIds.contains(event.documentId()))
                return CompletableFuture.failedFuture(new SecurityException("Widget outside granted document"));
            if (stopped.get() || paused || pausedDocuments.contains(event.documentId()) || !inFlight.compareAndSet(false, true))
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            var result = submit(() -> {
                try {
                    if (!documentIds.contains(event.documentId())) throw new SecurityException("Registration revoked");
                    exchange("widget.action", event); return (Void) null;
                } catch (InvocationFailure rejected) { throw rejected; }
                  catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                  finally { inFlight.set(false); scheduleEvents(); }
            });
            result.whenComplete((value, failure) -> { if (failure != null) inFlight.set(false); });
            return result;
        }

        /** Increases after a successful runner replacement. */
        public long generation() { return generation.get(); }

        private static boolean usesRevision12(de.richmarkdown.plugins.UiNode node) {
            return switch (node.kind()) {
                case VERTICAL_SPLIT, ICON_BUTTON -> true;
                case SCROLL, COMPOSER -> node.options().contains("limit") || node.options().contains("fill")
                        || node.children().stream().anyMatch(Handle::usesRevision12);
                default -> node.children().stream().anyMatch(Handle::usesRevision12);
            };
        }

        /** Requests a document-specific panel from a live v2 registration. */
        public CompletionStage<Void> showView(String documentId) {
            if (!serviceAllowed(documentId, "ui.panels")) {
                return CompletableFuture.failedFuture(new SecurityException("Panel denied"));
            }
            return v2Callback("ui.show", documentId, "ui.panels", documentId).thenApply(_ -> null);
        }

        /** Bounded UI callback dispatch; the host never invokes sandbox code on the FX thread. */
        public CompletionStage<Void> uiEvent(de.richmarkdown.plugins.UiEvent event) {
            return uiEvent(event, generation());
        }

        /** Rejects actions captured from a view belonging to an earlier runner. */
        public CompletionStage<Void> uiEvent(de.richmarkdown.plugins.UiEvent event, long expectedGeneration) {
            Objects.requireNonNull(event);
            if (manifest.apiVersion() != 2 || !documentIds.contains(event.documentId())
                    || !(manifest.permissions().contains("ui.panels") || manifest.permissions().contains("ui.commands.v2") || manifest.permissions().contains("ui.statusbar")))
                return CompletableFuture.failedFuture(new SecurityException("UI event denied"));
            if (stopped.get() || paused || pausedDocuments.contains(event.documentId()) || !inFlight.compareAndSet(false, true))
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            var result = submit(() -> {
                try {
                    if (generation() != expectedGeneration || !documentIds.contains(event.documentId())) return (Void) null;
                    exchange("ui.event", event); return (Void) null;
                } catch (InvocationFailure rejected) { throw rejected; }
                  catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                  finally { inFlight.set(false); scheduleEvents(); }
            });
            result.whenComplete((value, failure) -> { if (failure != null) inFlight.set(false); });
            return result;
        }

        /** Contextual callback with bounded admission. Ordinary typing never calls this method. */
        public CompletionStage<de.richmarkdown.plugins.EditorHooks.Result> editorHook(de.richmarkdown.plugins.EditorHooks.Request request) {
            String permission = switch (request.kind()) {
                case "WILL_SAVE", "WILL_CLOSE", "PASTE_TRANSFORM" -> "document.lifecycle.hooks";
                case "LINK", "OBJECT" -> "editor.interactions";
                default -> "editor.keyhooks";
            };
            return v2Callback("editor.hook", request.documentId(), permission, request).thenApply(value -> {
                try { return PluginV2Wire.read(value, de.richmarkdown.plugins.EditorHooks.Result.class); }
                catch (IOException invalid) { throw new java.util.concurrent.CompletionException(invalid); }
            });
        }
        private final java.util.ArrayDeque<de.richmarkdown.plugins.DocumentEventV2> v2Events = new java.util.ArrayDeque<>();
        private boolean v2Scheduled;
        /** Retains lifecycle ordering and compact deltas while another operation occupies the runner. */
        public void offerDocumentEventV2(de.richmarkdown.plugins.DocumentEventV2 event) {
            if (manifest.apiVersion() != 2 || !documentIds.contains(event.documentId()) || !manifest.permissions().contains("document.events.v2")) return;
            synchronized (v2Events) {
                if (v2Events.size() >= 128) { stop(PluginAudit.Kind.FAILED); return; }
                v2Events.addLast(event); scheduleV2Event();
            }
        }
        private void scheduleV2Event() {
            if (v2Scheduled || v2Events.isEmpty() || stopped.get()) return;
            v2Scheduled = true;
            try { watchdog.schedule(this::dispatchV2Event, 100, TimeUnit.MILLISECONDS); }
            catch (RejectedExecutionException closed) { v2Scheduled = false; }
        }
        private void dispatchV2Event() {
            de.richmarkdown.plugins.DocumentEventV2 event;
            synchronized (v2Events) {
                event = v2Events.pollFirst();
                if (event == null || stopped.get()) {
                    v2Scheduled = false;
                    return;
                }
            }
            documentEventV2(event).whenComplete((value, failure) -> {
                synchronized (v2Events) {
                    // Closing must also wait for a delta already removed from the queue.
                    v2Scheduled = false;
                    if (rejectedAdmission(failure) && documentIds.contains(event.documentId())) v2Events.addFirst(event);
                    scheduleV2Event();
                }
            });
        }

        private boolean rejectedAdmission(Throwable failure) {
            // documentEventV2 maps the callback result with thenApply.
            if (failure instanceof java.util.concurrent.CompletionException completion) {
                failure = completion.getCause();
            }
            return failure instanceof RejectedExecutionException;
        }
        /** Attempts ordered terminal delivery while the host has already revoked mutable document access. */
        public CompletionStage<Void> closeDocumentEventV2(de.richmarkdown.plugins.DocumentEventV2 event) {
            var result = new CompletableFuture<Void>();
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            class Delivery implements Runnable {
                @Override public void run() {
                    if (result.isDone()) return;
                    if (System.nanoTime() >= until || stopped.get()) { result.complete(null); return; }
                    synchronized (v2Events) {
                        if (!v2Events.isEmpty() || v2Scheduled) { retry(); return; }
                    }
                    documentEventV2(event).whenComplete((value, failure) -> {
                        if (rejectedAdmission(failure)) retry();
                        else if (failure != null) result.completeExceptionally(failure); else result.complete(null);
                    });
                }
                private void retry() {
                    try { watchdog.schedule(this, 25, TimeUnit.MILLISECONDS); }
                    catch (RejectedExecutionException closed) { result.complete(null); }
                }
            }
            result.completeOnTimeout(null, 2, TimeUnit.SECONDS); new Delivery().run(); return result;
        }
        public CompletionStage<Void> documentEventV2(de.richmarkdown.plugins.DocumentEventV2 event) {
            return v2Callback("document.event.v2", event.documentId(), "document.events.v2", event).thenApply(value -> null);
        }
        public CompletionStage<String> refreshField(String documentId, de.richmarkdown.plugins.DocumentModelV2.Field field) {
            if (!manifest.id().equals(field.pluginId())) return CompletableFuture.failedFuture(new SecurityException("Foreign field"));
            return v2Callback("field.refresh", documentId, "document.fields", new de.richmarkdown.plugins.DocumentModelV2.RefreshRequest(documentId, field)).thenApply(value -> {
                String text = value.getAsString(); if (text.length() > 16384) throw new IllegalArgumentException("Field value budget"); return text;
            });
        }
        private CompletionStage<JsonElement> v2Callback(String method, String documentId, String permission, Object argument) {
            if (manifest.apiVersion() != 2 || !documentIds.contains(documentId) || !manifest.permissions().contains(permission))
                return CompletableFuture.failedFuture(new SecurityException("Callback denied"));
            if (stopped.get() || paused || pausedDocuments.contains(documentId) || !inFlight.compareAndSet(false, true))
                return CompletableFuture.failedFuture(new RejectedExecutionException("Plugin stopped or busy"));
            var result = submit(() -> {
                try {
                    if (!documentIds.contains(documentId)) throw new InvocationFailure();
                    return exchange(method, argument);
                } catch (InvocationFailure rejected) { throw rejected; }
                  catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
                  finally { inFlight.set(false); scheduleEvents(); }
            });
            result.whenComplete((value, failure) -> { if (failure != null) inFlight.set(false); }); return result;
        }

        /** Pauses admission of new callbacks and commands. An already running callback keeps its original deadline. */
        public void pause() { paused = true; }

        /** Resumes admission and delivers the newest pending state for each document. */
        public void resume() { paused = false; scheduleEvents(); }

        /** Whether this handle currently rejects new plugin work at the host's request. */
        public boolean isPaused() { return paused; }

        /**
         * Offers bounded lifecycle metadata without invoking plugin code on the caller's thread.
         * While busy, each document retains its latest state; older revisions never replace newer ones.
         */
        public void offerDocumentEvent(de.richmarkdown.plugins.DocumentEvent event) {
            Objects.requireNonNull(event);
            if (!manifest.permissions().contains("document.events") || !documentIds.contains(event.documentId())) {
                throw new SecurityException("Document event outside granted scope");
            }
            if (stopped.get()) return;
            synchronized (pendingEvents) {
                if (stopped.get() || !documentIds.contains(event.documentId())) return;
                var previous = pendingEvents.get(event.documentId());
                if (previous == null || event.revision() > previous.revision()
                        || (event.revision() == previous.revision() && event.kind() != de.richmarkdown.plugins.DocumentEvent.Kind.CHANGED)) {
                    pendingEvents.put(event.documentId(), event);
                }
            }
            scheduleEvents();
        }

        private void scheduleEvents() {
            synchronized (pendingEvents) {
                if (stopped.get() || paused || pendingEvents.keySet().stream().noneMatch(id -> documentIds.contains(id) && !pausedDocuments.contains(id))
                        || !eventScheduled.compareAndSet(false, true)) return;
            }
            try { watchdog.schedule(this::dispatchEvent, 100, TimeUnit.MILLISECONDS); }
            catch (RejectedExecutionException closedWatchdog) { eventScheduled.set(false); }
        }

        private void dispatchEvent() {
            eventScheduled.set(false);
            if (stopped.get() || paused) return;
            if (!inFlight.compareAndSet(false, true)) { scheduleEvents(); return; }
            de.richmarkdown.plugins.DocumentEvent event;
            synchronized (pendingEvents) {
                event = pendingEvents.values().stream().filter(candidate -> documentIds.contains(candidate.documentId()) && !pausedDocuments.contains(candidate.documentId())).findFirst().orElse(null);
                if (event == null) { inFlight.set(false); return; }
                pendingEvents.remove(event.documentId());
            }
            var operation = submit(() -> {
                try {
                    if (!documentIds.contains(event.documentId())) throw new InvocationFailure();
                    exchange("document.event", event); return null;
                }
                catch (InvocationFailure failure) {
                    if (documentIds.contains(event.documentId())) stop(PluginAudit.Kind.FAILED);
                    throw failure;
                }
                catch (Exception failure) { stop(PluginAudit.Kind.FAILED); throw failure; }
            });
            operation.whenComplete((value, failure) -> {
                inFlight.set(false);
                if (failure != null && !stopped.get() && documentIds.contains(event.documentId())) {
                    synchronized (pendingEvents) {
                        if (documentIds.contains(event.documentId())) pendingEvents.putIfAbsent(event.documentId(), event);
                    }
                }
                scheduleEvents();
            });
        }

        private record ExportScope(String documentId, long revision, String exportId,
                java.util.List<de.richmarkdown.plugins.PluginResources.Resource> resources) { }
        private ExportScope operationResources;
        private de.richmarkdown.plugins.PluginSourceExport.Export operationSource;
        private boolean operationStream;
        private int streamOffset;
        private java.security.MessageDigest streamDigest;
        private java.util.function.BooleanSupplier operationConsent = () -> false;

        private java.util.concurrent.ScheduledFuture<?> operationTimeout;
        private JsonElement exchange(String method, Object argument) throws Exception {
            return exchange(method, argument, () -> false);
        }

        private JsonElement exchange(String method, Object argument, java.util.function.BooleanSupplier consent) throws Exception {
            if (stopped.get()) throw new IOException("Plugin stopped");
            operationSource = argument instanceof de.richmarkdown.plugins.PluginSourceExport.Export source ? source : null;
            operationResources = argument instanceof de.richmarkdown.plugins.PluginResources.Export export
                    ? new ExportScope(export.source().source().documentId(), export.source().source().revision(), export.exportId(), export.resources())
                    : operationSource == null ? null : new ExportScope(operationSource.documentId(), operationSource.revision(), operationSource.exportId(), operationSource.resources());
            operationConsent = consent;
            operationStream = method.equals("file.stream") || method.equals("file.source"); streamOffset = 0;
            streamDigest = operationStream ? java.security.MessageDigest.getInstance("SHA-256") : null;
            operationDocument = method.equals("ui.show") ? (String) argument
                    : operationResources != null ? operationResources.documentId()
                    : argument instanceof PluginExternalServices.AsyncHttpResult result ? result.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginExternalServices.Invocation request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.DocumentModelV2.RefreshRequest request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.EditorHooks.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.DocumentEventV2 event ? event.documentId()
                    : argument instanceof de.richmarkdown.plugins.UiEvent event ? event.documentId()
                    : argument instanceof de.richmarkdown.plugins.WidgetActionEvent event ? event.documentId()
                    : argument instanceof PluginCommand command ? command.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginFileFormats.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginRenderersV2.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginRenderers.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginBinaryFiles.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginFieldModelExport.Request request ? request.source().documentId()
                    : argument instanceof de.richmarkdown.plugins.PluginModelExport.Request request ? request.documentId()
                    : argument instanceof de.richmarkdown.plugins.DocumentEvent event ? event.documentId() : null;
            dataOnlyRendering = method.equals("render.v2") || method.equals("render") || method.equals("render.document") || method.equals("file.binary") || method.equals("file.model") || method.equals("file.model.fields") || method.equals("file.resources") || operationStream;
            long id = ++requests;
            long budget = argument instanceof de.richmarkdown.plugins.EditorHooks.Request request
                    ? hookTimeouts.getOrDefault(request.documentId(), 1000).longValue()
                    : method.equals("widget.action") ? 2000L
                    : method.equals("ui.event") && !manifest.permissions().contains("workspace.files.read")
                            && !manifest.permissions().contains(de.richmarkdown.plugins.WorkspaceAutomation.READ) ? 2000L
                    : deadline.toMillis();
            budget = Math.min(budget, deadline.toMillis());
            operationExpires = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budget);
            var timeout = watchdog.schedule(() -> stop(PluginAudit.Kind.TIMED_OUT), budget, TimeUnit.MILLISECONDS);
            operationTimeout = timeout;
            boolean activation = PluginWire.activationMethod(method);
            List<Exception> activationServiceFailures = activation ? new java.util.ArrayList<>() : List.of();
            try {
                writeFrame(PluginWire.request(id, method, argument));
                int calls = 0; int pageReads = 0; int resourceBytes = 0; int outputBytes = 0; int sourceBytes = 0;
                while (!stopped.get()) {
                    var frame = readFrame();
                    if (frame == null) throw new IOException("Plugin exited");
                    JsonObject message = frame.getAsJsonObject();
                    long receivedId = PluginWire.id(message);
                    if (!message.has("method")) {
                        if (receivedId != id) throw new IOException("Unsolicited response");
                        if (message.has("failed")) {
                            boolean diagnostic = activation && message.has("diagnostic");
                            if (diagnostic) PluginWire.fields(message, "id", "failed", "diagnostic");
                            else PluginWire.fields(message, "id", "failed");
                            if (!message.get("failed").isJsonPrimitive() || !message.get("failed").getAsJsonPrimitive().isBoolean()
                                    || !message.get("failed").getAsBoolean()) throw new IOException("Invalid failure response");
                            if (diagnostic) {
                                String details = PluginWire.string(message.get("diagnostic"));
                                if (details.length() > PluginWire.MAX_ACTIVATION_DIAGNOSTIC) throw new IOException("Invalid activation diagnostic");
                                throw new IOException("Plugin " + manifest.id() + " (" + method + "):\n" + details);
                            }
                            throw new InvocationFailure();
                        }
                        PluginWire.fields(message, "id", "result");
                        if (operationStream) {
                            var summary = PluginResourceWire.result(message.get("result"));
                            if (summary.length() != streamOffset || !summary.sha256().equals(java.util.HexFormat.of().formatHex(streamDigest.digest()))) {
                                throw new IOException("Output summary mismatch");
                            }
                        }
                        return message.get("result");
                    }
                    PluginWire.fields(message, "id", "method", "argument");
                    String serviceMethod = PluginWire.string(message.get("method"));
                    boolean pagedRead = manifest.apiVersion() == 2 && switch (serviceMethod) {
                        case "document.readRange", "document.structure" ->
                                argument instanceof de.richmarkdown.plugins.DocumentEventV2 || argument instanceof PluginCommand;
                        case "workspace.request" -> {
                            if (!(argument instanceof de.richmarkdown.plugins.UiEvent)) yield false;
                            var request = PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.PluginWorkspace.Request.class);
                            yield request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.LIST_MARKDOWN
                                    || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.READ_FILE;
                        }
                        default -> false;
                    };
                    if ((pagedRead ? ++pageReads > 768 : ++calls > (operationStream ? 1280 : operationResources == null ? 64 : 640))
                            || receivedId != ++serviceRequests) throw new IOException("Service request limit or sequence violation");
                    JsonObject response;
                    try {
                        if ("document.readCaret".equals(serviceMethod) && !(argument instanceof PluginCommand)
                                && !(manifest.apiVersion() == 2 && argument instanceof de.richmarkdown.plugins.UiEvent)) {
                            throw new SecurityException("Caret reads require an active document command or UI action");
                        }
                        if (operationSource != null && PluginWire.string(message.get("method")).equals("document.source")) {
                            var read = PluginSourceWire.read(message.get("argument"));
                            sourceBytes = Math.addExact(sourceBytes, read.length());
                            if (sourceBytes > de.richmarkdown.plugins.PluginSourceExport.MAX_BYTES) throw new IOException("Source transfer budget exceeded");
                        }
                        if (operationResources != null && PluginWire.string(message.get("method")).equals("document.resource")) {
                            var read = PluginResourceWire.read(message.get("argument"));
                            resourceBytes = Math.addExact(resourceBytes, read.length());
                            if (resourceBytes > de.richmarkdown.plugins.PluginResources.MAX_TOTAL_BYTES) throw new IOException("Resource transfer budget exceeded");
                        }
                        if (operationStream && PluginWire.string(message.get("method")).equals("file.writeChunk")) {
                            var write = PluginResourceWire.write(message.get("argument"));
                            outputBytes = Math.addExact(outputBytes, write.nextOffset() - write.offset());
                            if (outputBytes > de.richmarkdown.plugins.PluginStreamExport.MAX_BYTES) throw new IOException("Output transfer budget exceeded");
                        }
                        if (System.nanoTime() >= operationExpires) throw new java.util.concurrent.TimeoutException("Operation expired");
                        response = PluginWire.response(receivedId, service(message));
                    }
                    catch (Exception denied) {
                        if (activation) activationServiceFailures.add(new IOException("Host service " + serviceMethod + " failed", denied));
                        response = PluginWire.failure(receivedId);
                    }
                    if (stopped.get()) throw new IOException("Plugin revoked");
                    writeFrame(response);
                }
                throw new IOException("Plugin stopped");
            } catch (IOException | RuntimeException failure) {
                activationServiceFailures.forEach(failure::addSuppressed);
                if (activation && System.nanoTime() >= operationExpires)
                    throw new IOException("Plugin " + manifest.id() + " timed out during " + method + " (" + budget + " ms)", failure);
                throw failure;
            } finally { operationDocument = null; operationResources = null; operationSource = null; operationStream = false; streamOffset = 0; streamDigest = null; operationConsent = () -> false; dataOnlyRendering = false; timeout.cancel(false);
                if (operationTimeout != null) operationTimeout.cancel(false); operationTimeout = null; }
        }

        private long contentRevision(String id, long expected, CompletionStage<Long> operation) throws Exception {
            Long result = operation.toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
            if (result == null || result < expected || !documentIds.contains(id)) throw new IOException("Invalid or revoked content result");
            return result;
        }

        private Object service(JsonObject message) throws Exception {
            String method = PluginWire.string(message.get("method"));
            if (dataOnlyRendering && !method.equals("settings.read")
                    && !(method.equals("document.resource") && operationResources != null)
                    && !(method.equals("document.source") && operationSource != null)
                    && !(method.equals("file.writeChunk") && operationStream)) {
                throw new SecurityException("Rendering admits source data and consented settings reads only");
            }
            var command = method.equals("document.command") ? PluginWire.documentCommand(message.get("argument")) : null;
            if (method.equals("session.read") || method.equals("session.write")) {
                if (manifest.apiVersion() != 2 || operationDocument == null || !documentIds.contains(operationDocument)
                        || closed || stopped.get()) throw new SecurityException("Session revoked");
                var argument = message.get("argument");
                if (method.equals("session.read")) return memory.read(PluginWire.string(argument));
                return memory.write(PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginSessionData.class));
            }
            String permission = switch (method) {
                case "preview.interactive" -> "preview.render.v2";
                case "net.http.cancel", "net.http.configuration", "net.http.configuration.details", "net.http.async.configured" -> "net.http.async";
                case "ipc.register", "ipc.call" -> "ipc.services";
                case "workspace.automation" -> de.richmarkdown.plugins.WorkspaceAutomation.READ;
                case "workspace.request" -> PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.PluginWorkspace.Request.class).requiredPermission();
                case "host.command" -> PluginV2Wire.read(message.get("argument"), de.richmarkdown.plugins.HostCommand.class).requiredPermission();
                case "document.model.read" -> "document.model.import";
                case "document.model.write" -> "document.model.import";
                case "document.fields.read" -> "document.fields";
                case "document.fields.write" -> "document.fields";
                case "document.layout.read" -> "document.layout";
                case "document.layout.write" -> "document.layout";
                case "document.metadata.read" -> "document.metadata";
                case "document.metadata.write" -> "document.metadata";
                case "document.annotations.read" -> "document.annotations";
                case "document.annotations.write" -> "document.annotations";
                case "document.image.stream" -> "document.model.import";
                case "editor.hooks" -> "document.read";
                case "document.resource" -> "content.resources";
                case "document.source" -> "content.source";
                case "file.writeChunk" -> "file.stream";
                case "document.command" -> command.requiredPermission();
                case "document.readRange" -> "document.read";
                case "document.readCaret" -> "document.caret.read";
                case "document.table", "document.richTable", "document.objects" -> "document.structure";
                case "settings.read", "settings.write" -> "settings";
                default -> method;
            };
            if (closed || stopped.get() || !manifest.permissions().contains(permission)) throw new SecurityException("Service denied");
            SharedSession settingsSession = sharedSession;
            String settingsDocument = operationDocument;
            java.util.function.BooleanSupplier settingsAllowed = () -> settingsSession == null
                    ? hostPermissions.contains("settings") : settingsSession.settingsAllowed(settingsDocument);
            if (permission.equals("settings") && !settingsAllowed.getAsBoolean()) throw new SecurityException("Settings consent denied for document");
            JsonElement argument = message.get("argument");
            if (method.startsWith("document.") && (method.endsWith(".read") || method.endsWith(".write") || method.equals("document.image.stream"))) {
                String access = method.endsWith(".read") ? "document.read" : "document.edit";
                if (!manifest.permissions().contains(access)) throw new SecurityException("Live document access denied");
            }
            return switch (method) {
                case "preview.interactive" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginUi ui)) throw new SecurityException("V2 preview required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginRenderersV2.Preview.class);
                    if (!serviceAllowed(request.documentId(), "preview.render.v2")) throw new SecurityException("Preview denied");
                    ui.showInteractivePreview(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS); yield Boolean.TRUE;
                }
                case "net.http.cancel" -> {
                    var request = PluginV2Wire.read(argument, PluginExternalServices.HttpCancellation.class);
                    if (!request.documentId().equals(operationDocument) || !serviceAllowed(request.documentId(), "net.http.async"))
                        throw new SecurityException("HTTP cancellation denied");
                    cancelHttp(request.documentId(), request.requestId());
                    yield Boolean.TRUE;
                }
                case "net.http.configuration" -> {
                    String document = PluginWire.string(argument);
                    if (manifest.apiVersion() != 2 || !document.equals(operationDocument)
                            || !serviceAllowed(document, "net.http.async"))
                        throw new SecurityException("Network configuration denied");
                    refreshIfDesktop();
                    yield httpEndpointConfiguration(manifest.id()).map(HttpEndpointConfiguration::parameter).orElse("");
                }
                case "net.http.configuration.details" -> {
                    String document = PluginWire.string(argument);
                    if (manifest.apiVersion() != 2 || !document.equals(operationDocument)
                            || !serviceAllowed(document, "net.http.async"))
                        throw new SecurityException("Network configuration denied");
                    refreshIfDesktop();
                    yield configurationDetails();
                }
                case "net.http.async.configured" -> {
                    if (manifest.apiVersion() != 2) throw new SecurityException("V2 services required");
                    refreshIfDesktop();
                    var request = PluginV2Wire.read(argument, PluginExternalServices.ConfiguredHttpRequest.class);
                    submitHttp(request.request(), request.generation());
                    yield Boolean.TRUE;
                }
                case "net.http.async" -> {
                    if (manifest.apiVersion() != 2) throw new SecurityException("V2 services required");
                    submitHttp(PluginV2Wire.read(argument, PluginExternalServices.AsyncHttpRequest.class), null);
                    yield Boolean.TRUE;
                }
                case "net.http" -> {
                    if (manifest.apiVersion() != 2) throw new SecurityException("V2 services required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginExternalServices.HttpRequest.class);
                    var endpoints = servicePolicy;
                    if (!serviceAllowed(request.documentId(), "net.http") || endpoints == null || endpoints.trust() != effectivePolicy(manifest.id())
                            || endpoints.http().getOrDefault(manifest.id(), Set.of()).stream().noneMatch(endpoint -> endpoint.allows(java.net.URI.create(request.url())))) throw new SecurityException("Network endpoint denied");
                    long now = System.nanoTime(); if (now - httpWindow >= TimeUnit.MINUTES.toNanos(1)) { httpWindow = now; httpCount = 0; }
                    if (++httpCount > 10) throw new SecurityException("HTTP rate budget");
                    var response = PluginHttpBroker.request(request);
                    if (servicePolicy != endpoints || !serviceAllowed(request.documentId(), "net.http")) throw new SecurityException("Network policy revoked");
                    yield response;
                }
                case "ipc.register" -> {
                    if (manifest.apiVersion() != 2) throw new SecurityException("V2 services required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginExternalServices.Registration.class);
                    if (!serviceAllowed(request.documentId(), "ipc.services")) throw new SecurityException("Service consent denied");
                    advertisedServices = request; yield Boolean.TRUE;
                }
                case "ipc.call" -> {
                    if (manifest.apiVersion() != 2) throw new SecurityException("V2 services required");
                    yield callService(PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginExternalServices.Call.class));
                }
                case "workspace.request" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginWorkspace workspace)) throw new SecurityException("V2 workspace required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.PluginWorkspace.Request.class);
                    if (!documentIds.contains(request.documentId()) || (request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_FILE
                            || request.operation() == de.richmarkdown.plugins.PluginWorkspace.Operation.OPEN_PROJECT_MARKDOWN)
                            && !manifest.permissions().contains("workspace.files.read")) throw new SecurityException("Workspace denied");
                    yield workspace.workspace(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "workspace.automation" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginWorkspace workspace))
                        throw new SecurityException("V2 workspace required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.WorkspaceAutomation.Request.class);
                    if (!request.documentId().equals(operationDocument) || !documentIds.contains(request.documentId())
                            || request.requiredPermissions().stream().anyMatch(grant -> !serviceAllowed(request.documentId(), grant)))
                        throw new SecurityException("Workspace automation denied");
                    yield workspace.automateWorkspace(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "host.command" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginWorkspace workspace)) throw new SecurityException("V2 workspace required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.HostCommand.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield workspace.executeHostCommand(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.model.read" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Query.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.readDocumentModel(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.model.write" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Transaction.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    if (request.model().fields().stream().anyMatch(field -> field.type().equals("PLUGIN_FIELD") && !manifest.id().equals(field.pluginId()))) throw new SecurityException("Foreign plugin field");
                    yield live.importDocumentModel(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.fields.read" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Query.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.readFields(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.fields.write" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.FieldEdit.class);
                    if (!documentIds.contains(request.query().documentId())) throw new SecurityException("Document denied");
                    if (request.field() != null && request.field().type().equals("PLUGIN_FIELD") && !manifest.id().equals(request.field().pluginId())) throw new SecurityException("Foreign plugin field");
                    yield live.editField(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.layout.read" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Query.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.readLayout(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.layout.write" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.LayoutEdit.class);
                    if (!documentIds.contains(request.query().documentId())) throw new SecurityException("Document denied");
                    yield live.editLayout(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.metadata.read" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Query.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.readMetadata(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.metadata.write" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.MetadataEdit.class);
                    if (!documentIds.contains(request.query().documentId())) throw new SecurityException("Document denied");
                    yield live.editMetadata(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.annotations.read" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.Query.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.readAnnotations(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.annotations.write" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentModelV2.AnnotationsEdit.class);
                    if (!documentIds.contains(request.query().documentId())) throw new SecurityException("Document denied");
                    yield live.editAnnotations(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.image.stream" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginLiveModel live)) throw new SecurityException("Live model requires v2");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.DocumentImageStreamEdit.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield live.uploadImage(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "editor.hooks" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.EditorHooks.Host hooks)) throw new SecurityException("V2 hooks required");
                    var request = PluginV2Wire.read(argument, de.richmarkdown.plugins.EditorHooks.Registration.class);
                    if (!documentIds.contains(request.documentId()) || !request.rules().isEmpty() && !manifest.permissions().contains("input.rules.v2")
                            || !request.keys().isEmpty() && !manifest.permissions().contains("editor.keyhooks")
                            || request.interactions() && !manifest.permissions().contains("editor.interactions")
                            || !request.lifecycle().isEmpty() && !manifest.permissions().contains("document.lifecycle.hooks")) throw new SecurityException("Hook permission denied");
                    hooks.registerHooks(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    hookTimeouts.put(request.documentId(), request.timeoutMillis()); yield Boolean.TRUE;
                }
                case "ui.panels" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginUi ui)) throw new SecurityException("V2 UI required");
                    var view = PluginV2Wire.read(argument, de.richmarkdown.plugins.UiView.class);
                    if (!documentIds.contains(view.documentId()) || !view.commands().isEmpty() && !manifest.permissions().contains("ui.commands.v2")
                            || !view.status().isEmpty() && !manifest.permissions().contains("ui.statusbar")) throw new SecurityException("UI contribution denied");
                    if (minimumApiRevision < 12 && usesRevision12(view.root()))
                        throw new SecurityException("UI requires signed revision 12");
                    ui.publishUiView(view).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS); yield Boolean.TRUE;
                }
                case "ui.dialogs" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginUi ui)) throw new SecurityException("V2 UI required");
                    var spec = PluginV2Wire.read(argument, de.richmarkdown.plugins.DialogSpec.class);
                    if (!documentIds.contains(spec.documentId())) throw new SecurityException("Document denied");
                    if (System.nanoTime() >= operationExpires) throw new java.util.concurrent.TimeoutException("Operation expired");
                    // A human interaction has its own bounded deadline. Normal callbacks retain the short operation budget.
                    if (operationTimeout != null) operationTimeout.cancel(false);
                    operationTimeout = watchdog.schedule(() -> stop(PluginAudit.Kind.TIMED_OUT), spec.timeoutMillis() + 2000L, TimeUnit.MILLISECONDS);
                    try { yield ui.showDialog(spec).toCompletableFuture().get(spec.timeoutMillis() + 1000L, TimeUnit.MILLISECONDS); }
                    finally {
                        operationTimeout.cancel(false);
                        operationExpires = System.nanoTime() + deadline.toNanos();
                        operationTimeout = watchdog.schedule(() -> stop(PluginAudit.Kind.TIMED_OUT), deadline.toMillis(), TimeUnit.MILLISECONDS);
                    }
                }
                case "editor.overlays", "editor.widgets", "editor.folding" -> {
                    if (manifest.apiVersion() != 2 || !(context instanceof de.richmarkdown.plugins.PluginPresentation presentation))
                        throw new SecurityException("Presentation requires v2 host");
                    CompletionStage<Void> update;
                    String id;
                    if (method.equals("editor.overlays")) {
                        var request = PluginPresentationWire.overlays(argument); id = request.documentId();
                        if (!documentIds.contains(id)) throw new SecurityException("Document denied"); update = presentation.replaceOverlays(request);
                    } else if (method.equals("editor.widgets")) {
                        var request = PluginPresentationWire.widgets(argument); id = request.documentId();
                        if (!documentIds.contains(id)) throw new SecurityException("Document denied"); update = presentation.replaceWidgets(request);
                    } else {
                        var request = PluginPresentationWire.folds(argument); id = request.documentId();
                        if (!documentIds.contains(id)) throw new SecurityException("Document denied"); update = presentation.replaceFoldRanges(request);
                    }
                    update.toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    yield Boolean.TRUE;
                }
                case "settings.read" -> {
                    if (!argument.isJsonNull()) throw new IOException("Unexpected settings read argument");
                    var snapshot = readStoredSettings();
                    if (!settingsAllowed.getAsBoolean()) throw new SecurityException("Settings consent revoked");
                    yield snapshot;
                }
                case "settings.write" -> {
                    var update = argument.getAsJsonObject();
                    PluginWire.fields(update, "expectedRevision", "values");
                    long revision = PluginWire.revision(update.get("expectedRevision"));
                    var values = new java.util.HashMap<String, String>();
                    if (update.getAsJsonObject("values").size() > 64) throw new IOException("Too many settings values");
                    for (var entry : update.getAsJsonObject("values").entrySet()) values.put(entry.getKey(), PluginWire.string(entry.getValue()));
                    yield writeStoredSettings(new PluginSettings.Update(revision, values), settingsAllowed);
                }
                case "file.writeChunk" -> {
                    var request = PluginResourceWire.write(argument);
                    var export = operationResources;
                    if (!operationStream || export == null || !operationConsent.getAsBoolean()
                            || !request.documentId().equals(export.documentId())
                            || request.revision() != export.revision()
                            || !request.exportId().equals(export.exportId()) || request.offset() != streamOffset) {
                        throw new SecurityException("Output scope or sequence denied");
                    }
                    Integer next = context.writeExportChunk(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (next == null || next != request.nextOffset() || !operationConsent.getAsBoolean()) throw new IOException("Invalid or revoked output acknowledgement");
                    streamDigest.update(java.util.Base64.getDecoder().decode(request.data())); streamOffset = next;
                    yield next;
                }
                case "document.source" -> {
                    var request = PluginSourceWire.read(argument);
                    var export = operationSource;
                    if (export == null || !operationConsent.getAsBoolean()
                            || !request.documentId().equals(export.documentId()) || request.revision() != export.revision()
                            || !request.exportId().equals(export.exportId()) || request.offset() > export.length()) {
                        throw new SecurityException("Source scope denied");
                    }
                    var chunk = context.readExportSource(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!request.equals(chunk.request()) || chunk.totalLength() != export.length() || !operationConsent.getAsBoolean()) {
                        throw new IOException("Invalid or revoked source result");
                    }
                    yield new de.richmarkdown.plugins.PluginSourceExport.Chunk(chunk.request(), chunk.totalLength(), chunk.data());
                }
                case "document.resource" -> {
                    var request = PluginResourceWire.read(argument);
                    var export = operationResources;
                    if (export == null || !operationConsent.getAsBoolean()
                            || !request.documentId().equals(export.documentId())
                            || request.revision() != export.revision()
                            || !request.exportId().equals(export.exportId())) throw new SecurityException("Resource scope denied");
                    var resource = export.resources().stream().filter(item -> item.id().equals(request.resourceId())).findFirst().orElseThrow();
                    if (request.offset() > resource.length()) throw new SecurityException("Resource range denied");
                    var chunk = context.readExportResource(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!request.equals(chunk.request()) || chunk.totalLength() != resource.length() || !chunk.mediaType().equals(resource.mediaType())
                            || !operationConsent.getAsBoolean()) throw new IOException("Invalid or revoked resource result");
                    // Validate even trusted host implementations before constructing a frame.
                    yield new de.richmarkdown.plugins.PluginResources.Chunk(chunk.request(), chunk.totalLength(), chunk.mediaType(), chunk.data());
                }
                case "document.read" -> {
                    String id = PluginWire.string(argument);
                    if (!documentIds.contains(id)) throw new SecurityException("Document denied");
                    var read = manifest.apiVersion() == 2 && context instanceof de.richmarkdown.plugins.PluginDocumentReads.Provider provider
                            ? provider.readDocumentV2(id) : context.readDocument(id);
                    var snapshot = read.toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!id.equals(snapshot.documentId())) throw new IOException("Host returned a different document");
                    // Bound host results before Gson constructs a JSON tree or escapes document text.
                    de.richmarkdown.plugins.PluginDocumentReads.validate(snapshot, manifest.apiVersion());
                    yield snapshot;
                }
                case "document.links" -> {
                    var request = PluginWire.links(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield contentRevision(request.documentId(), request.revision(), context.applyLinks(request));
                }
                case "document.images" -> {
                    var request = PluginWire.imageEdit(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield contentRevision(request.documentId(), request.revision(), context.applyImageEdit(request));
                }
                case "document.blocks" -> {
                    var request = PluginWire.blockEdit(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield contentRevision(request.documentId(), request.revision(), context.applyBlockEdit(request));
                }
                case "document.command" -> {
                    if (!documentIds.contains(command.documentId())) throw new SecurityException("Document denied");
                    var result = context.executeDocumentCommand(command).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!command.documentId().equals(result.documentId()) || result.revision() < command.revision()
                            || !documentIds.contains(command.documentId())) throw new IOException("Invalid or revoked command result");
                    yield result;
                }
                case "document.edit" -> {
                    JsonObject edit = argument.getAsJsonObject();
                    PluginWire.fields(edit, "documentId", "revision", "changes");
                    PluginWire.string(edit.get("documentId"));
                    JsonElement revision = edit.get("revision");
                    if (!revision.isJsonPrimitive() || !revision.getAsJsonPrimitive().isNumber()
                            || !revision.getAsString().matches("0|[1-9][0-9]{0,17}")) throw new IOException("Invalid revision");
                    if (edit.getAsJsonArray("changes").size() > 1000) throw new IOException("Too many edits");
                    for (JsonElement change : edit.getAsJsonArray("changes")) {
                        PluginWire.fields(change.getAsJsonObject(), "start", "end", "text");
                        PluginWire.index(change.getAsJsonObject().get("start"));
                        PluginWire.index(change.getAsJsonObject().get("end"));
                        PluginWire.string(change.getAsJsonObject().get("text"));
                    }
                    var request = PluginWire.JSON.fromJson(edit, DocumentEdit.class);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield context.applyEdit(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "views" -> {
                    JsonObject view = argument.getAsJsonObject();
                    PluginWire.fields(view, "documentId", "revision", "diagnostics", "panels");
                    String id = PluginWire.string(view.get("documentId"));
                    if (!documentIds.contains(id)) throw new SecurityException("Document denied");
                    JsonElement revision = view.get("revision");
                    if (!revision.isJsonPrimitive() || !revision.getAsJsonPrimitive().isNumber()
                            || !revision.getAsString().matches("0|[1-9][0-9]{0,17}")) throw new IOException("Invalid revision");
                    if (view.getAsJsonArray("diagnostics").size() > 256 || view.getAsJsonArray("panels").size() > 4) {
                        throw new IOException("Too many view elements");
                    }
                    for (JsonElement element : view.getAsJsonArray("diagnostics")) {
                        JsonObject diagnostic = element.getAsJsonObject();
                        PluginWire.fields(diagnostic, "start", "end", "severity", "message");
                        PluginWire.index(diagnostic.get("start")); PluginWire.index(diagnostic.get("end"));
                        PluginWire.string(diagnostic.get("severity")); PluginWire.string(diagnostic.get("message"));
                    }
                    for (JsonElement element : view.getAsJsonArray("panels")) {
                        PluginWire.fields(element.getAsJsonObject(), "title", "text");
                        PluginWire.string(element.getAsJsonObject().get("title"));
                        PluginWire.string(element.getAsJsonObject().get("text"));
                    }
                    var request = PluginWire.JSON.fromJson(view, de.richmarkdown.plugins.PluginView.class);
                    context.publishView(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    yield Boolean.TRUE;
                }
                case "document.tables" -> {
                    var request = PluginWire.tableEdit(argument);
                    if (!documentIds.contains(request.documentId()) || !manifest.permissions().containsAll(request.requiredPermissions())) {
                        throw new SecurityException("Table content permission denied");
                    }
                    yield contentRevision(request.documentId(), request.revision(), context.applyTableEdit(request));
                }
                case "document.table", "document.richTable" -> {
                    var request = PluginWire.position(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    var operation = method.equals("document.richTable") ? context.readRichTable(request) : context.readTable(request);
                    var result = operation.toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!request.documentId().equals(result.documentId()) || request.revision() != result.revision() || request.position() != result.position() || !documentIds.contains(request.documentId())) {
                        throw new IOException("Host returned a different table scope");
                    }
                    yield result;
                }
                case "document.objects" -> {
                    var request = PluginWire.objects(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    var result = context.readObjects(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!request.documentId().equals(result.documentId()) || request.revision() != result.revision()
                            || request.start() != result.start() || result.entries().size() > request.limit()
                            || !documentIds.contains(request.documentId())) throw new IOException("Host returned a different object scope");
                    yield result;
                }
                case "document.structure" -> {
                    var request = PluginWire.structure(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    var result = context.readStructure(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!request.documentId().equals(result.documentId()) || request.revision() != result.revision() || request.start() != result.start()
                            || result.paragraphs().size() > request.limit() || !documentIds.contains(request.documentId())) throw new IOException("Host returned a different structure scope");
                    yield result;
                }
                case "document.paragraphs" -> {
                    var request = PluginWire.paragraphFormatting(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield context.applyParagraphFormatting(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.format" -> {
                    var request = PluginWire.formatting(argument);
                    if (!documentIds.contains(request.documentId())) throw new SecurityException("Document denied");
                    yield context.applyFormatting(request).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                }
                case "document.readCaret" -> {
                    String id = PluginWire.string(argument);
                    if (!id.equals(operationDocument) || !documentIds.contains(id)) {
                        throw new SecurityException("Document denied");
                    }
                    var caret = context.readDocumentCaret(id).toCompletableFuture()
                            .get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (caret == null || !id.equals(caret.documentId()) || !documentIds.contains(id)) {
                        throw new IOException("Invalid or revoked caret");
                    }
                    yield caret;
                }
                case "document.readRange" -> {
                    JsonObject range = argument.getAsJsonObject();
                    PluginWire.fields(range, "documentId", "start", "end");
                    String id = PluginWire.string(range.get("documentId"));
                    if (!documentIds.contains(id)) throw new SecurityException("Document denied");
                    int start = PluginWire.index(range.get("start"));
                    int end = PluginWire.index(range.get("end"));
                    if (end < start || end - start > DocumentSlice.MAX_TEXT_LENGTH) throw new IOException("Invalid range");
                    var slice = context.readDocumentRange(id, start, end).toCompletableFuture().get(deadline.toMillis(), TimeUnit.MILLISECONDS);
                    if (!id.equals(slice.documentId()) || slice.start() != start || slice.text().length() != end - start) {
                        throw new IOException("Host returned a different document range");
                    }
                    yield slice;
                }
                default -> throw new SecurityException("Unknown service");
            };
        }

        private void removeDocument(String id) {
            documentIds.remove(id); pausedDocuments.remove(id);
            httpJobs.forEach((key, job) -> {
                if (key.startsWith(id + ":") && httpJobs.remove(key, job)) job.cancel(true);
            });
            synchronized (pendingEvents) { pendingEvents.remove(id); }
        }

        private void stop(PluginAudit.Kind kind) {
            if (!stopped.compareAndSet(false, true)) return;
            memory.close();
            synchronized (pendingEvents) { pendingEvents.clear(); }
            pausedDocuments.clear();
            httpJobs.values().forEach(job -> job.cancel(true));
            httpJobs.clear();
            hookTimeouts.clear();
            try { revoke.run(); }
            catch (RuntimeException ignored) { /* A host notification must not prevent process cleanup. */ }
            finally {
                event(manifest.id(), kind);
                CLEANUP.execute(() -> {
                    Throwable failure = null;
                    try { synchronized (processLifecycle) { process.close(); } }
                    catch (RuntimeException cleanupFailure) { failure = cleanupFailure; }
                    finally {
                        if (failure == null) {
                            running.remove(manifest.id(), this);
                            var shared = sharedSession;
                            if (shared != null) sharedSessions.remove(manifest.id(), shared);
                            PROCESS_SLOTS.release();
                            terminated.complete(null);
                        } else {
                            // A failed kill must never make room for another potentially live process.
                            terminated.completeExceptionally(failure);
                        }
                    }
                });
            }
        }

        /** Revokes immediately and kills the process away from the calling thread. Never await on FX. */
        public CompletionStage<Void> closeAsync() {
            stop(PluginAudit.Kind.STOPPED);
            return terminated.minimalCompletionStage();
        }

        /** Completes after transport cleanup and release of the global process slot. */
        public CompletionStage<Void> termination() { return terminated.minimalCompletionStage(); }

        /** Stops and awaits process cleanup. UI owners must use {@link #closeAsync()} instead. */
        @Override public void close() { closeAsync().toCompletableFuture().join(); }
    }

    private void stop(String id, PluginAudit.Kind kind) {
        Handle handle = running.get(id);
        if (handle != null) handle.stop(kind);
    }

    private <T> CompletionStage<T> submit(java.util.concurrent.Callable<T> action) {
        var result = new CompletableFuture<T>();
        try {
            requireOpen();
            WORKERS.execute(() -> {
                try {
                    if (result.isDone()) return;
                    synchronized (this) { requireOpen(); }
                    result.complete(action.call());
                }
                catch (Exception failure) { result.completeExceptionally(failure); }
            });
        } catch (RuntimeException rejected) { result.completeExceptionally(rejected); }
        return result;
    }

    private static final class InvocationFailure extends IOException {
        private static final long serialVersionUID = 1L;
        InvocationFailure() { super("Plugin request failed"); }
    }

    private void requireOpen() { if (closed) throw new IllegalStateException("Plugin registry closed"); }

    private void event(String id, PluginAudit.Kind kind) {
        try { audit.record(new PluginAudit.Event(Instant.now(), id, kind)); }
        catch (RuntimeException ignored) { /* Audit failures must not prevent revocation or process cleanup. */ }
    }

    /** Revokes all capabilities immediately and returns completion of asynchronous process cleanup. */
    public CompletionStage<Void> closeAsync() {
        if (closeRequested.compareAndSet(false, true)) {
            closed = true;
            // Do not acquire the registry monitor on the UI thread: an admitted launch or
            // protected package read may still own it. Existing sessions revoke immediately.
            for (Handle handle : List.copyOf(running.values())) handle.closeAsync();
            watchdog.execute(() -> {
                CompletableFuture<?>[] cleanup;
                synchronized (this) {
                    // Includes a launcher admitted before close, even if its process arrived later.
                    cleanup = List.copyOf(running.values()).stream()
                            .map(handle -> handle.closeAsync().toCompletableFuture()).toArray(CompletableFuture<?>[]::new);
                }
                CompletableFuture.allOf(cleanup).whenComplete((value, failure) -> {
                    if (failure == null) closedCleanup.complete(null);
                    else closedCleanup.completeExceptionally(failure);
                });
            });
            watchdog.shutdown();
        }
        return closedCleanup.minimalCompletionStage();
    }

    /** Stops accepting work and awaits cleanup. UI owners must use {@link #closeAsync()} instead. */
    @Override public void close() { closeAsync().toCompletableFuture().join(); }
}
