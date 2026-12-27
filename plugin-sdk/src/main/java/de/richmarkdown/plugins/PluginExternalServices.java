/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;

/** Optional external capabilities. Network access stays exclusively in the trusted broker. */
public interface PluginExternalServices {
    record HttpRequest(String documentId, String url, String method, String contentType, String data) {
        public HttpRequest {
            V2Checks.id(documentId); V2Checks.text(url, 2048); V2Checks.text(data, 87384);
            URI uri = URI.create(url);
            if (!Set.of("https", "http").contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null
                    || uri.getPort() < -1 || uri.getPort() == 0 || uri.getPort() > 65535 || !uri.toASCIIString().equals(url)
                    || Arrays.stream(uri.getRawPath().split("/", -1)).anyMatch(part -> part.equals(".") || part.equals(".."))
                    || !uri.normalize().equals(uri) || uri.getRawPath().contains("%") || uri.getRawPath().contains("\\")
                    || url.chars().anyMatch(c -> c <= 32 || c >= 127) || !Set.of("GET", "HEAD", "POST").contains(method)
                    || !Set.of("", "application/json", "text/plain", "application/octet-stream").contains(contentType)) throw new IllegalArgumentException("Invalid HTTP request");
            byte[] decoded = Base64.getDecoder().decode(data);
            if (decoded.length > 65536 || !Base64.getEncoder().encodeToString(decoded).equals(data)
                    || !method.equals("POST") && (!data.isEmpty() || !contentType.isEmpty())) throw new IllegalArgumentException("HTTP request body budget");
        }
    }
    record HttpResult(int status, Map<String,String> headers, String data) {
        public HttpResult {
            headers = Map.copyOf(headers); V2Checks.values(headers); V2Checks.text(data, 87384);
            if (status < 100 || status > 599 || Base64.getDecoder().decode(data).length > 65536) throw new IllegalArgumentException("HTTP response budget");
        }
    }
    /** Asynchronous JSON POST to a host-configured endpoint. Credentials stay in the broker. */
    record AsyncHttpRequest(String documentId, String requestId, String data) {
        public AsyncHttpRequest {
            V2Checks.id(documentId); V2Checks.id(requestId); V2Checks.text(data, 87384);
            byte[] decoded = Base64.getDecoder().decode(data);
            if (decoded.length > 65536 || !Base64.getEncoder().encodeToString(decoded).equals(data))
                throw new IllegalArgumentException("HTTP request body budget");
        }
    }
    record AsyncHttpResult(String documentId, String requestId, HttpResult response, String error) {
        public AsyncHttpResult {
            V2Checks.id(documentId); V2Checks.id(requestId); V2Checks.text(error, 256);
            if ((response == null) == error.isEmpty()) throw new IllegalArgumentException("Expected response or error");
        }
    }
    record HttpCancellation(String documentId, String requestId) {
        public HttpCancellation { V2Checks.id(documentId); V2Checks.id(requestId); }
    }
    /** Reads this plugin's configured nonsecret service parameter, or an empty string when unconfigured. */
    default CompletionStage<String> httpConfiguration(String documentId) { return unavailable(); }
    /** Opaque configuration generation, valid only for the current broker session. */
    record HttpConfiguration(String parameter, String generation) {
        public HttpConfiguration {
            V2Checks.text(parameter, 256);
            if (!generation.isEmpty()) V2Checks.id(generation);
        }
    }
    record ConfiguredHttpRequest(AsyncHttpRequest request, String generation) {
        public ConfiguredHttpRequest {
            Objects.requireNonNull(request);
            V2Checks.id(generation);
        }
    }
    default CompletionStage<HttpConfiguration> httpConfigurationDetails(String documentId) { return unavailable(); }
    default CompletionStage<Void> submitConfiguredHttp(ConfiguredHttpRequest request) { return unavailable(); }
    default CompletionStage<Void> submitHttp(AsyncHttpRequest request) { return unavailable(); }
    default CompletionStage<Void> cancelHttp(HttpCancellation request) { return unavailable(); }
    record Registration(String documentId, Set<String> services) {
        public Registration { V2Checks.id(documentId); services = Set.copyOf(services); services.forEach(V2Checks::id); if (services.size() > 16) throw new IllegalArgumentException("Service count budget"); }
    }
    record Call(String documentId, String pluginId, String serviceId, Map<String,String> values) {
        public Call { V2Checks.id(documentId); V2Checks.id(pluginId); V2Checks.id(serviceId); values = Map.copyOf(values); V2Checks.values(values); if (values.toString().length() > 16384) throw new IllegalArgumentException("Service request budget"); }
    }
    /** Caller identity is inserted by the broker, never accepted from plugin payloads. */
    record Invocation(String documentId, String callerPluginId, String serviceId, Map<String,String> values) {
        public Invocation { V2Checks.id(documentId); V2Checks.id(callerPluginId); V2Checks.id(serviceId); values = Map.copyOf(values); V2Checks.values(values); }
    }
    record Reply(Map<String,String> values) {
        public Reply { values = Map.copyOf(values); V2Checks.values(values); if (values.toString().length() > 16384) throw new IllegalArgumentException("Service response budget"); }
    }
    default CompletionStage<HttpResult> http(HttpRequest request) { return unavailable(); }
    default CompletionStage<Void> registerServices(Registration registration) { return unavailable(); }
    default CompletionStage<Reply> callService(Call request) { return unavailable(); }
    private static <T> CompletionStage<T> unavailable() { return CompletableFuture.failedFuture(new UnsupportedOperationException("External services unavailable")); }
}
