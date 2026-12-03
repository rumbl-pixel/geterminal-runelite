package com.geterminal.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.geterminal.GeTerminalConfig;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;

public class LocalBridgeServerTest {
    private final Gson gson = new Gson();
    private LocalBridgeServer bridge;

    @After
    public void tearDown() {
        if (bridge != null) {
            bridge.stop();
        }
    }

    @Test
    public void localBridgeIsOptInByDefault() {
        GeTerminalConfig defaults = new GeTerminalConfig() {
        };
        assertFalse(defaults.enableLocalBridge());
        assertTrue(defaults.localBridgeAllowedOrigins().contains("http://localhost:3000"));
        assertEquals("", defaults.localBridgeToken());
    }

    @Test
    public void healthQueueDismissAndDeleteWorkOverLoopback() throws Exception {
        AtomicReference<LocalBridgeServer.QueuedFlip> received = new AtomicReference<>();
        bridge = new LocalBridgeServer(gson, () -> "TestRSN", received::set);
        bridge.start(0);
        int port = bridge.getBoundPort();
        assertTrue(port > 0);

        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;

        // 1. Health check (no Origin header -> no wildcard ACAO)
        HttpResponse<String> health = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
        assertNull(health.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertEquals("Origin", health.headers().firstValue("Vary").orElse(null));
        JsonObject healthJson = gson.fromJson(health.body(), JsonObject.class);
        assertTrue(healthJson.get("ok").getAsBoolean());
        assertEquals("TestRSN", healthJson.get("rsn").getAsString());
        assertEquals(0, healthJson.get("queuedCount").getAsInt());

        // 2. Queue flip
        String body = "{\"itemId\":4151,\"itemName\":\"Abyssal whip\",\"buyPrice\":1500000,\"sellPrice\":1600000,\"quantity\":5,\"side\":\"buy\"}";
        HttpResponse<String> post = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, post.statusCode());
        assertNotNull(received.get());
        assertEquals(4151, received.get().itemId);
        assertEquals(1_500_000L, received.get().buyPrice);
        assertEquals(1, bridge.getQueuedFlips().size());

        // 3. Re-sending same itemId deduplicates
        String body2 = "{\"itemId\":4151,\"itemName\":\"Abyssal whip\",\"buyPrice\":1510000,\"sellPrice\":1610000,\"quantity\":10,\"side\":\"buy\"}";
        client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body2))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(1, bridge.getQueuedFlips().size());
        assertEquals(1_510_000L, bridge.getQueuedFlips().get(0).buyPrice);

        // 4. Dismiss single item
        assertTrue(bridge.dismissQueuedFlip(4151));
        assertEquals(0, bridge.getQueuedFlips().size());
        assertFalse(bridge.dismissQueuedFlip(4151));

        // 5. Queue again then DELETE clears queue
        client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body2))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(1, bridge.getQueuedFlips().size());

        HttpResponse<String> del = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue")).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, del.statusCode());
        assertEquals(0, bridge.getQueuedFlips().size());
    }

    @Test
    public void corsAllowlistPnaPreflightAndSharedTokenEnforced() throws Exception {
        String allowedOrigin = "https://ge-terminal.vercel.app";
        String token = "bridge-secret-xyz";
        bridge = new LocalBridgeServer(
                gson,
                () -> "Trader",
                null,
                null,
                "http://localhost:3000, " + allowedOrigin,
                token);
        bridge.start(0);
        int port = bridge.getBoundPort();
        String base = "http://127.0.0.1:" + port;
        HttpClient client = HttpClient.newHttpClient();

        // 1. Disallowed origin gets 403 on both GET and OPTIONS preflight
        HttpResponse<String> evilGet = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health"))
                        .header("Origin", "https://evil.example")
                        .header(LocalBridgeServer.TOKEN_HEADER, token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, evilGet.statusCode());
        assertNull(evilGet.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        HttpResponse<String> evilOpt = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Origin", "https://evil.example")
                        .header("Access-Control-Request-Private-Network", "true")
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, evilOpt.statusCode());
        assertNull(evilOpt.headers().firstValue("Access-Control-Allow-Private-Network").orElse(null));

        // 2. Allowlisted HTTPS origin PNA preflight returns 204 + exact Origin + PNA header without requiring token
        HttpResponse<String> pnaOpt = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Origin", allowedOrigin)
                        .header("Access-Control-Request-Private-Network", "true")
                        .method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(204, pnaOpt.statusCode());
        assertEquals(allowedOrigin, pnaOpt.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
        assertEquals("true", pnaOpt.headers().firstValue("Access-Control-Allow-Private-Network").orElse(null));
        assertTrue(pnaOpt.headers().firstValue("Access-Control-Allow-Headers").orElse("")
                .contains(LocalBridgeServer.TOKEN_HEADER));
        assertEquals("Origin", pnaOpt.headers().firstValue("Vary").orElse(null));

        // 3. Missing or wrong token returns 401 (with CORS header so browser can read error)
        HttpResponse<String> missingTok = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health"))
                        .header("Origin", allowedOrigin)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, missingTok.statusCode());
        assertEquals(allowedOrigin, missingTok.headers().firstValue("Access-Control-Allow-Origin").orElse(null));

        HttpResponse<String> wrongTok = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health"))
                        .header("Origin", allowedOrigin)
                        .header(LocalBridgeServer.TOKEN_HEADER, "wrong-secret")
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(401, wrongTok.statusCode());

        // 4. Valid origin + valid token returns 200
        HttpResponse<String> validHealth = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health"))
                        .header("Origin", allowedOrigin)
                        .header(LocalBridgeServer.TOKEN_HEADER, token)
                        .GET()
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, validHealth.statusCode());
        assertEquals(allowedOrigin, validHealth.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
    }

    @Test
    public void rejectsOversizedPayloadWith413MalformedJsonWith400AndSanitizesItemName() throws Exception {
        bridge = new LocalBridgeServer(gson, () -> "Trader", null);
        bridge.start(0);
        int port = bridge.getBoundPort();
        String base = "http://127.0.0.1:" + port;
        HttpClient client = HttpClient.newHttpClient();

        // 1. Oversized payload (> 16 KB) -> 413 Payload Too Large
        StringBuilder huge = new StringBuilder(20_000);
        huge.append("{\"itemId\":4151,\"itemName\":\"");
        for (int i = 0; i < 18_000; i++) {
            huge.append('A');
        }
        huge.append("\"}");
        HttpResponse<String> tooLarge = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(huge.toString()))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(413, tooLarge.statusCode());

        // 2. Malformed JSON -> 400
        HttpResponse<String> badJson = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{not-valid"))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(400, badJson.statusCode());

        // 3. Sanitize control chars, CRLF, HTML tags, and length <= 128
        StringBuilder longName = new StringBuilder();
        longName.append("<html>Bad\\r\\nName");
        for (int i = 0; i < 200; i++) {
            longName.append('x');
        }
        String dirtyPayload = "{\"itemId\":4151,\"itemName\":\"" + longName + "\",\"buyPrice\":100,\"sellPrice\":200,\"quantity\":1}";
        HttpResponse<String> sanitizedResp = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue-flip"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(dirtyPayload))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, sanitizedResp.statusCode());
        String savedName = bridge.getQueuedFlips().get(0).itemName;
        assertFalse(savedName.contains("\r"));
        assertFalse(savedName.contains("\n"));
        assertFalse(savedName.contains("<"));
        assertFalse(savedName.contains(">"));
        assertTrue(savedName.length() <= 128);
    }
}
