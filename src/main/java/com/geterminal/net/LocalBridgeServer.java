package com.geterminal.net;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/**
 * Local-only loopback HTTP bridge (127.0.0.1) allowing the Next.js GE Terminal web app
 * to check plugin health and push flip intents directly into RuneLite.
 */
@Slf4j
public final class LocalBridgeServer {
    public static final int DEFAULT_PORT = 8477;
    private static final int MAX_BODY_BYTES = 16_384;
    private static final int MAX_QUEUE_SIZE = 25;

    public static final class QueuedFlip {
        public int itemId;
        public String itemName;
        public long buyPrice;
        public long sellPrice;
        public int quantity;
        public String side;
        public long queuedAtMs;
    }

    private final Gson gson;
    private final Supplier<String> rsnSupplier;
    private final Consumer<QueuedFlip> onFlipQueued;
    private final CopyOnWriteArrayList<QueuedFlip> queue = new CopyOnWriteArrayList<>();

    private HttpServer server;
    private ExecutorService httpExecutor;

    public LocalBridgeServer(Gson gson, Supplier<String> rsnSupplier, Consumer<QueuedFlip> onFlipQueued) {
        this.gson = gson;
        this.rsnSupplier = rsnSupplier != null ? rsnSupplier : () -> "";
        this.onFlipQueued = onFlipQueued;
    }

    public synchronized void start(int port) throws IOException {
        stop();
        int bindPort = port == 0 ? 0 : Math.max(1024, Math.min(65535, port));
        InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), bindPort);
        HttpServer http = HttpServer.create(addr, 16);
        http.createContext("/health", this::handleHealth);
        http.createContext("/queue-flip", this::handleQueueFlip);
        http.createContext("/queue", this::handleQueue);

        httpExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "ge-terminal-bridge");
            t.setDaemon(true);
            return t;
        });
        http.setExecutor(httpExecutor);
        http.start();
        server = http;
        log.info("GE Terminal local bridge listening on http://127.0.0.1:{}", getBoundPort());
    }

    public synchronized void stop() {
        if (server != null) {
            try {
                server.stop(0);
            } catch (Throwable ex) {
                log.debug("Error stopping local bridge: {}", ex.getMessage());
            }
            server = null;
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
            httpExecutor = null;
        }
    }

    public synchronized int getBoundPort() {
        return server != null ? server.getAddress().getPort() : -1;
    }

    public List<QueuedFlip> getQueuedFlips() {
        return new ArrayList<>(queue);
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("plugin", "ge-terminal");
        payload.put("rsn", safeString(rsnSupplier.get()));
        payload.put("queuedCount", queue.size());
        sendJson(ex, 200, payload);
    }

    private void handleQueue(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        String method = ex.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("items", getQueuedFlips());
            sendJson(ex, 200, payload);
            return;
        }
        if ("DELETE".equalsIgnoreCase(method)) {
            queue.clear();
            sendJson(ex, 200, Map.of("ok", true));
            return;
        }
        sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
    }

    private void handleQueueFlip(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
            return;
        }

        String body = readBody(ex.getRequestBody());
        QueuedFlip incoming;
        try {
            incoming = gson.fromJson(body, QueuedFlip.class);
        } catch (JsonSyntaxException e) {
            sendJson(ex, 400, Map.of("ok", false, "error", "Invalid JSON payload"));
            return;
        }

        if (incoming == null || incoming.itemId <= 0) {
            sendJson(ex, 400, Map.of("ok", false, "error", "itemId must be a positive integer"));
            return;
        }

        incoming.itemName = incoming.itemName == null ? ("Item #" + incoming.itemId) : incoming.itemName.trim();
        incoming.buyPrice = Math.max(0L, incoming.buyPrice);
        incoming.sellPrice = Math.max(0L, incoming.sellPrice);
        incoming.quantity = Math.max(1, incoming.quantity);
        incoming.side = "sell".equalsIgnoreCase(incoming.side) ? "sell" : "buy";
        incoming.queuedAtMs = System.currentTimeMillis();

        // Deduplicate by itemId and place latest at front
        queue.removeIf(q -> q.itemId == incoming.itemId);
        queue.add(0, incoming);
        while (queue.size() > MAX_QUEUE_SIZE) {
            queue.remove(queue.size() - 1);
        }

        if (onFlipQueued != null) {
            try {
                onFlipQueued.accept(incoming);
            } catch (Throwable t) {
                log.debug("onFlipQueued listener error: {}", t.getMessage());
            }
        }

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("queued", incoming);
        payload.put("queuedCount", queue.size());
        sendJson(ex, 200, payload);
    }

    private boolean handleCorsPreflight(HttpExchange ex) throws IOException {
        Headers headers = ex.getResponseHeaders();
        headers.set("Access-Control-Allow-Origin", "*");
        headers.set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        headers.set("Access-Control-Allow-Headers", "Content-Type");
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private void sendJson(HttpExchange ex, int status, Object body) throws IOException {
        byte[] bytes = gson.toJson(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    private static String readBody(InputStream in) throws IOException {
        byte[] buf = in.readNBytes(MAX_BODY_BYTES);
        return new String(buf, StandardCharsets.UTF_8);
    }

    private static String safeString(String s) {
        return s == null ? "" : s;
    }
}
