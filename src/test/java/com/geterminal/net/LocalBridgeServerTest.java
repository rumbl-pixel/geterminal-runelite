package com.geterminal.net;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Test;

import static org.junit.Assert.*;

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
    public void healthQueueAndDeleteWorkOverLoopback() throws Exception {
        AtomicReference<LocalBridgeServer.QueuedFlip> received = new AtomicReference<>();
        bridge = new LocalBridgeServer(gson, () -> "TestRSN", received::set);
        bridge.start(0);
        int port = bridge.getBoundPort();
        assertTrue(port > 0);

        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;

        // 1. Health check
        HttpResponse<String> health = client.send(
                HttpRequest.newBuilder(URI.create(base + "/health")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, health.statusCode());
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

        // 4. Delete clears queue
        HttpResponse<String> del = client.send(
                HttpRequest.newBuilder(URI.create(base + "/queue")).DELETE().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, del.statusCode());
        assertEquals(0, bridge.getQueuedFlips().size());
    }
}
