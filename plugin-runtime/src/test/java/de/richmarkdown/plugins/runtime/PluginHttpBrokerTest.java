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
    @Test void boundsStreamingResponsesAndDoesNotFollowRedirects() throws Exception {
        assertEquals("OK", new String(Base64.getDecoder().decode(exchange("HTTP/1.1 200 OK\r\nContent-Length: 2\r\n\r\nOK").data()), StandardCharsets.UTF_8));
        assertEquals(302, exchange("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:1/private\r\nContent-Length: 0\r\n\r\n").status());
        assertThrows(Exception.class, () -> exchange("HTTP/1.1 200 OK\r\nContent-Length: 65537\r\n\r\n" + "x".repeat(65537)));
        assertEquals("OK", new String(Base64.getDecoder().decode(exchange("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n2\r\nOK\r\n0\r\n\r\n").data()), StandardCharsets.UTF_8));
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
}
