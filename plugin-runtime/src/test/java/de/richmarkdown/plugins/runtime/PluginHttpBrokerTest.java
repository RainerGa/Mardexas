/* Copyright (C) 2026 Rainer Garbotz. SPDX-License-Identifier: GPL-3.0-or-later */
package de.richmarkdown.plugins.runtime;
import de.richmarkdown.plugins.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class PluginHttpBrokerTest {
    @Test void diagnosticsDistinguishTransportFailuresWithoutLeakingExceptionMessages() {
        assertEquals("HTTP timeout", PluginHttpBroker.diagnostic(new ExecutionException(
                new java.net.http.HttpTimeoutException("secret-uri"))));
        assertEquals("HTTP connection failed", PluginHttpBroker.diagnostic(new ConnectException("private address")));
        assertEquals("HTTP TLS verification failed", PluginHttpBroker.diagnostic(new javax.net.ssl.SSLException("private certificate")));
        assertEquals("HTTP request cancelled", PluginHttpBroker.diagnostic(new CancellationException("private data")));
        assertEquals("HTTP endpoint revoked", PluginHttpBroker.diagnostic(new SecurityException("secret")));
    }

    @Test void boundsStreamingResponsesAndDoesNotFollowRedirects() throws Exception {
        assertEquals("OK", new String(Base64.getDecoder().decode(exchange("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK").data()), StandardCharsets.UTF_8));
        assertEquals(302, exchange("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:1/private\r\nContent-Length: 0\r\n\r\n").status());
        assertThrows(Exception.class, () -> exchange("HTTP/1.1 200 OK\r\nContent-Length: 65537\r\n\r\n" + "x".repeat(65537)));
        assertEquals("OK", new String(Base64.getDecoder().decode(exchange("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nOK\r\n0\r\n\r\n").data()), StandardCharsets.UTF_8));
    }
    @Test void preservesProviderErrorResponsesForCompatibilityFallback() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); var worker = Executors.newSingleThreadExecutor()) {
            var serving = worker.submit(() -> {
                try (var client = socket.accept()) {
                    client.setSoTimeout(3000);
                    var input = new java.io.BufferedInputStream(client.getInputStream());
                    var header = new java.io.ByteArrayOutputStream();
                    while (!header.toString(StandardCharsets.US_ASCII).endsWith("\r\n\r\n")) {
                        int next = input.read();
                        if (next < 0) throw new java.io.EOFException();
                        header.write(next);
                    }
                    int length = header.toString(StandardCharsets.US_ASCII).lines()
                            .filter(line -> line.toLowerCase(Locale.ROOT).startsWith("content-length:"))
                            .mapToInt(line -> Integer.parseInt(line.substring(line.indexOf(':') + 1).strip()))
                            .findFirst().orElseThrow();
                    assertEquals(length, input.readNBytes(length).length);
                    byte[] data = "{\"error\":\"response_format unsupported\"}".getBytes(StandardCharsets.UTF_8);
                    client.getOutputStream().write(("HTTP/1.1 400 Bad Request\r\nContent-Length: " + data.length
                            + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    client.getOutputStream().write(data);
                }
                return null;
            });
            String payload = Base64.getEncoder().encodeToString("{\"model\":\"test\"}".getBytes(StandardCharsets.UTF_8));
            var result = PluginHttpBroker.request(new PluginExternalServices.HttpRequest("doc",
                    "http://localhost:" + socket.getLocalPort() + "/api", "POST", "application/json", payload));
            assertEquals(400, result.status());
            assertEquals("{\"error\":\"response_format unsupported\"}", new String(Base64.getDecoder().decode(result.data()), StandardCharsets.UTF_8));
            serving.get(4, TimeUnit.SECONDS);
        }
    }

    @Test void cancelsAResponseWhoseBodyNeverCompletes() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); var worker = Executors.newSingleThreadExecutor()) {
            var serving = worker.submit(() -> {
                try (var client = socket.accept()) {
                    client.setSoTimeout(5000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) { }
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nx".getBytes(StandardCharsets.US_ASCII));
                    client.getOutputStream().flush();
                    // Cancellation must close the connection without waiting for the missing body byte.
                    try { assertEquals(-1, client.getInputStream().read()); }
                    catch (SocketException reset) { /* Cancellation may reset rather than finish the connection. */ }
                }
                return null;
            });
            long started = System.nanoTime();
            assertThrows(Exception.class, () -> PluginHttpBroker.request(new PluginExternalServices.HttpRequest(
                    "doc", "http://localhost:" + socket.getLocalPort() + "/api", "GET", "", "")));
            assertTrue(System.nanoTime() - started < TimeUnit.MILLISECONDS.toNanos(4500), "HTTP cancellation must return promptly");
            serving.get(6, TimeUnit.SECONDS);
        }
    }
    @Test void configuredCredentialAndExtendedDeadlineAreUsedOnlyByBroker() throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); var worker = Executors.newSingleThreadExecutor()) {
            var serving = worker.submit(() -> {
                try (var client = socket.accept()) {
                    client.setSoTimeout(5000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    var headers = new ArrayList<String>();
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) headers.add(line);
                    assertTrue(headers.contains("Authorization: Bearer test-credential"));
                    Thread.sleep(2200);
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nOK".getBytes(StandardCharsets.US_ASCII));
                }
                return null;
            });
            var result = PluginHttpBroker.request(new PluginExternalServices.HttpRequest("doc",
                    "http://localhost:" + socket.getLocalPort() + "/api", "POST", "application/json", ""),
                    java.time.Duration.ofSeconds(5), "test-credential");
            assertEquals(200, result.status());
            assertFalse(result.headers().containsKey("Authorization"));
            serving.get(6, TimeUnit.SECONDS);
        }
    }
    private static PluginExternalServices.HttpResult exchange(String response) throws Exception {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress()); var worker = Executors.newSingleThreadExecutor()) {
            var serving = worker.submit(() -> {
                try (var client = socket.accept()) {
                    client.setSoTimeout(3000);
                    var reader = new java.io.BufferedReader(new java.io.InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII));
                    for (String line; (line = reader.readLine()) != null && !line.isEmpty();) { }
                    client.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
                } catch (java.io.IOException disconnected) { /* Oversized replies can be cancelled by the receiver. */ }
            });
            try { return PluginHttpBroker.request(new PluginExternalServices.HttpRequest("doc", "http://localhost:" + socket.getLocalPort() + "/api", "GET", "", "")); }
            finally { socket.close(); serving.get(4, TimeUnit.SECONDS); }
        }
    }

    @Test void exposesOnlyBoundedApprovedHeadersAndAcceptsTheExactBodyLimit() throws Exception {
        var response = exchange("HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nETag: " + "x".repeat(1025)
                + "\r\nSet-Cookie: private\r\nLast-Modified: yesterday\r\nContent-Length: 65536\r\n\r\n"
                + "a".repeat(65536));
        assertEquals(Map.of("content-type", "text/plain", "last-modified", "yesterday"), response.headers());
        assertEquals(65536, Base64.getDecoder().decode(response.data()).length);
        assertEquals("HTTP request failed", PluginHttpBroker.diagnostic(new CompletionException(null)));
        assertEquals("HTTP request failed", PluginHttpBroker.diagnostic(new java.io.IOException("private")));
        assertEquals("HTTP connection failed", PluginHttpBroker.diagnostic(new UnknownHostException("private")));
    }
}
