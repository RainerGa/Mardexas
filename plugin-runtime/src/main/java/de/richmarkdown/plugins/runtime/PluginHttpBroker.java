/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.io.ByteArrayOutputStream;
import java.net.*;
import java.net.http.*;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.Flow;

/** Redirect-free, cookie-free HTTP client with a bounded streaming subscriber and absolute deadline. */
final class PluginHttpBroker {
    private PluginHttpBroker() { }
    static PluginExternalServices.HttpResult request(PluginExternalServices.HttpRequest request) throws Exception {
        return request(request, Duration.ofSeconds(2), "");
    }
    static PluginExternalServices.HttpResult request(PluginExternalServices.HttpRequest request,
            Duration timeout, String bearer) throws Exception {
        var direct = new ProxySelector() {
            @Override public List<Proxy> select(URI uri) { return List.of(Proxy.NO_PROXY); }
            @Override public void connectFailed(URI uri, SocketAddress address, java.io.IOException failure) { }
        };
        try (var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).followRedirects(HttpClient.Redirect.NEVER)
                .proxy(direct).version(HttpClient.Version.HTTP_1_1).build()) {
            var builder = HttpRequest.newBuilder(URI.create(request.url())).timeout(timeout);
            if (!bearer.isEmpty()) builder.header("Authorization", "Bearer " + bearer);
            if (!request.contentType().isEmpty()) builder.header("Content-Type", request.contentType());
            var body = request.data().isEmpty() ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofByteArray(Base64.getDecoder().decode(request.data()));
            builder.method(request.method(), body);
            var subscriber = new LimitedBody();
            var pending = client.sendAsync(builder.build(), info -> subscriber);
            try {
                var result = pending.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                var headers = new HashMap<String,String>();
                for (String name : List.of("content-type", "etag", "last-modified")) result.headers().firstValue(name).ifPresent(value -> {
                    if (value.length() <= 1024) headers.put(name, value);
                });
                return new PluginExternalServices.HttpResult(result.statusCode(), headers, Base64.getEncoder().encodeToString(result.body()));
            } finally { subscriber.cancel(); pending.cancel(true); }
        }
    }
    /** Returns a bounded diagnostic without exposing URLs, credentials or provider data. */
    static String diagnostic(Throwable failure) {
        while (failure instanceof ExecutionException || failure instanceof CompletionException) {
            if (failure.getCause() == null) break;
            failure = failure.getCause();
        }
        return switch (failure) {
            case java.net.http.HttpTimeoutException _, TimeoutException _ -> "HTTP timeout";
            case javax.net.ssl.SSLException _ -> "HTTP TLS verification failed";
            case ConnectException _, UnknownHostException _, java.nio.channels.UnresolvedAddressException _ -> "HTTP connection failed";
            case InterruptedException _, CancellationException _ -> "HTTP request cancelled";
            case SecurityException _ -> "HTTP endpoint revoked";
            default -> "HTTP request failed";
        };
    }

    private static final class LimitedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> result = new CompletableFuture<>();
        private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        private Flow.Subscription subscription;
        @Override public CompletionStage<byte[]> getBody() {
            return result.thenApply(byte[]::clone).minimalCompletionStage();
        }
        @Override public synchronized void onSubscribe(Flow.Subscription value) {
            if (subscription != null || result.isDone()) { value.cancel(); return; }
            subscription = value; value.request(1);
        }
        @Override public synchronized void onNext(List<ByteBuffer> buffers) {
            if (result.isDone()) return;
            long length = buffers.stream().mapToLong(ByteBuffer::remaining).sum();
            if (bytes.size() + length > 65536) { result.completeExceptionally(new java.io.IOException("HTTP response budget")); cancel(); return; }
            for (var buffer : buffers) { byte[] chunk = new byte[buffer.remaining()]; buffer.get(chunk); bytes.writeBytes(chunk); }
            subscription.request(1);
        }
        @Override public synchronized void onError(Throwable failure) { result.completeExceptionally(failure); }
        @Override public synchronized void onComplete() { result.complete(bytes.toByteArray()); }
        synchronized void cancel() { if (subscription != null) subscription.cancel(); result.completeExceptionally(new CancellationException("HTTP request closed")); }
    }
}
