package com.geterminal.net;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;

/**
 * Opt-in local-only loopback HTTP bridge (127.0.0.1) allowing allowlisted GE Terminal web origins
 * to check plugin health and push flip intents into RuneLite (display/queue only; never submits offers).
 */
@Slf4j
public final class LocalBridgeServer {
    public static final int DEFAULT_PORT = 8477;
    public static final String TOKEN_HEADER = "X-GE-Terminal-Token";
    public static final String DEFAULT_ALLOWED_ORIGINS = "http://localhost:3000,http://127.0.0.1:3000";

    private static final int MAX_BODY_BYTES = 16_384;
    private static final int MAX_QUEUE_SIZE = 25;
    private static final int MAX_ITEM_NAME_LEN = 128;
    private static final int WORKER_THREADS = 4;
    private static final int MAX_PENDING_TASKS = 32;
    private static final long READ_TIMEOUT_MS = 5_000L;

    static {
        // Bound JDK HttpServer request/response/idle timeouts against Slowloris before ServerConfig loads.
        setDefaultProperty("sun.net.httpserver.maxReqTime", "5");
        setDefaultProperty("sun.net.httpserver.maxRspTime", "10");
        setDefaultProperty("sun.net.httpserver.idleInterval", "10");
        setDefaultProperty("sun.net.httpserver.maxIdleConnections", "16");
    }

    private static void setDefaultProperty(String key, String value) {
        if (System.getProperty(key) == null) {
            System.setProperty(key, value);
        }
    }

    private static final class PayloadTooLargeException extends IOException {
        PayloadTooLargeException() {
            super("Payload exceeds " + MAX_BODY_BYTES + " byte limit");
        }
    }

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
    private final Runnable onQueueChanged;
    private final Object queueLock = new Object();
    private final List<QueuedFlip> queue = new ArrayList<>();

    private volatile Set<String> allowedOrigins;
    private volatile String sharedToken;

    private HttpServer server;
    private ExecutorService httpExecutor;

    public LocalBridgeServer(Gson gson, Supplier<String> rsnSupplier, Consumer<QueuedFlip> onFlipQueued) {
        this(gson, rsnSupplier, onFlipQueued, null, DEFAULT_ALLOWED_ORIGINS, "");
    }

    public LocalBridgeServer(
            Gson gson,
            Supplier<String> rsnSupplier,
            Consumer<QueuedFlip> onFlipQueued,
            Runnable onQueueChanged,
            String allowedOriginsCsv,
            String sharedToken) {
        this.gson = gson;
        this.rsnSupplier = rsnSupplier != null ? rsnSupplier : () -> "";
        this.onFlipQueued = onFlipQueued;
        this.onQueueChanged = onQueueChanged;
        updateSecurityConfig(allowedOriginsCsv, sharedToken);
    }

    public void updateSecurityConfig(String allowedOriginsCsv, String sharedToken) {
        this.allowedOrigins = parseAllowedOrigins(allowedOriginsCsv);
        this.sharedToken = sharedToken == null ? "" : sharedToken.trim();
    }

    public synchronized void start(int port) throws IOException {
        stop();
        int bindPort = port == 0 ? 0 : Math.max(1024, Math.min(65535, port));
        InetSocketAddress addr = new InetSocketAddress(InetAddress.getByName("127.0.0.1"), bindPort);
        HttpServer http = HttpServer.create(addr, 16);
        http.createContext("/health", ex -> handleSafely(ex, this::handleHealth));
        http.createContext("/queue-flip", ex -> handleSafely(ex, this::handleQueueFlip));
        http.createContext("/queue", ex -> handleSafely(ex, this::handleQueue));

        AtomicInteger threadNum = new AtomicInteger(1);
        ThreadFactory factory = r -> {
            Thread t = new Thread(r, "ge-terminal-bridge-" + threadNum.getAndIncrement());
            t.setDaemon(true);
            return t;
        };
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                WORKER_THREADS,
                WORKER_THREADS,
                30L,
                TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(MAX_PENDING_TASKS),
                factory,
                new ThreadPoolExecutor.AbortPolicy());
        pool.allowCoreThreadTimeOut(true);
        httpExecutor = pool;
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
        synchronized (queueLock) {
            return new ArrayList<>(queue);
        }
    }

    public boolean dismissQueuedFlip(int itemId) {
        boolean removed;
        synchronized (queueLock) {
            removed = queue.removeIf(q -> q.itemId == itemId);
        }
        if (removed) {
            notifyQueueChanged();
        }
        return removed;
    }

    public void clearQueuedFlips() {
        boolean changed;
        synchronized (queueLock) {
            changed = !queue.isEmpty();
            queue.clear();
        }
        if (changed) {
            notifyQueueChanged();
        }
    }

    @FunctionalInterface
    private interface ExchangeHandler {
        void handle(HttpExchange ex) throws IOException;
    }

    private void handleSafely(HttpExchange ex, ExchangeHandler delegate) {
        try {
            delegate.handle(ex);
        } catch (IOException exIo) {
            log.debug("Local bridge I/O error: {}", exIo.getMessage());
        } catch (Throwable t) {
            log.debug("Local bridge handler error: {}", t.getMessage());
            try {
                sendJson(ex, 500, Map.of("ok", false, "error", "Internal bridge error"));
            } catch (IOException ignored) {
                // Connection already closed
            }
        } finally {
            try {
                ex.close();
            } catch (Throwable ignored) {
                // Best-effort close
            }
        }
    }

    private void handleHealth(HttpExchange ex) throws IOException {
        if (handleCorsAndAuth(ex)) return;
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
            return;
        }
        int queuedCount;
        synchronized (queueLock) {
            queuedCount = queue.size();
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("plugin", "ge-terminal");
        payload.put("rsn", safeString(rsnSupplier.get()));
        payload.put("queuedCount", queuedCount);
        sendJson(ex, 200, payload);
    }

    private void handleQueue(HttpExchange ex) throws IOException {
        if (handleCorsAndAuth(ex)) return;
        String method = ex.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("ok", true);
            payload.put("items", getQueuedFlips());
            sendJson(ex, 200, payload);
            return;
        }
        if ("DELETE".equalsIgnoreCase(method)) {
            clearQueuedFlips();
            sendJson(ex, 200, Map.of("ok", true));
            return;
        }
        sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
    }

    private void handleQueueFlip(HttpExchange ex) throws IOException {
        if (handleCorsAndAuth(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("ok", false, "error", "Method not allowed"));
            return;
        }

        String contentLengthHeader = ex.getRequestHeaders().getFirst("Content-Length");
        if (contentLengthHeader != null) {
            try {
                long declared = Long.parseLong(contentLengthHeader.trim());
                if (declared > MAX_BODY_BYTES) {
                    sendJson(ex, 413, Map.of("ok", false, "error", "Payload exceeds 16 KB limit"));
                    return;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to bounded stream read
            }
        }

        String body;
        try {
            body = readBody(ex.getRequestBody());
        } catch (PayloadTooLargeException tooLarge) {
            sendJson(ex, 413, Map.of("ok", false, "error", "Payload exceeds 16 KB limit"));
            return;
        }

        QueuedFlip incoming;
        try {
            incoming = gson.fromJson(body, QueuedFlip.class);
        } catch (JsonParseException e) {
            sendJson(ex, 400, Map.of("ok", false, "error", "Invalid JSON payload"));
            return;
        }

        if (incoming == null || incoming.itemId <= 0) {
            sendJson(ex, 400, Map.of("ok", false, "error", "itemId must be a positive integer"));
            return;
        }

        incoming.itemName = sanitizeItemName(incoming.itemName, incoming.itemId);
        incoming.buyPrice = Math.max(0L, incoming.buyPrice);
        incoming.sellPrice = Math.max(0L, incoming.sellPrice);
        incoming.quantity = Math.max(1, incoming.quantity);
        incoming.side = "sell".equalsIgnoreCase(incoming.side) ? "sell" : "buy";
        incoming.queuedAtMs = System.currentTimeMillis();

        int queuedCount;
        synchronized (queueLock) {
            queue.removeIf(q -> q.itemId == incoming.itemId);
            queue.add(0, incoming);
            while (queue.size() > MAX_QUEUE_SIZE) {
                queue.remove(queue.size() - 1);
            }
            queuedCount = queue.size();
        }

        if (onFlipQueued != null) {
            try {
                onFlipQueued.accept(incoming);
            } catch (Throwable t) {
                log.debug("onFlipQueued listener error: {}", t.getMessage());
            }
        }
        notifyQueueChanged();

        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("queued", incoming);
        payload.put("queuedCount", queuedCount);
        sendJson(ex, 200, payload);
    }

    /**
     * Enforces Origin allowlist CORS + Private Network Access (PNA) preflight + optional shared token.
     *
     * @return true if the exchange has already been answered (403, 204 preflight, or 401).
     */
    private boolean handleCorsAndAuth(HttpExchange ex) throws IOException {
        Headers reqHeaders = ex.getRequestHeaders();
        Headers respHeaders = ex.getResponseHeaders();
        respHeaders.set("Vary", "Origin");

        String rawOrigin = reqHeaders.getFirst("Origin");
        if (rawOrigin != null && !rawOrigin.trim().isEmpty()) {
            String normalizedOrigin = normalizeOrigin(rawOrigin);
            if (normalizedOrigin == null || !allowedOrigins.contains(normalizedOrigin)) {
                sendJson(ex, 403, Map.of(
                        "ok", false,
                        "error", "Origin not allowlisted in RuneLite plugin"));
                return true;
            }
            respHeaders.set("Access-Control-Allow-Origin", rawOrigin.trim());
            respHeaders.set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
            respHeaders.set("Access-Control-Allow-Headers", "Content-Type, " + TOKEN_HEADER);
            if ("true".equalsIgnoreCase(reqHeaders.getFirst("Access-Control-Request-Private-Network"))) {
                respHeaders.set("Access-Control-Allow-Private-Network", "true");
            }
        } else if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            respHeaders.set("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
            respHeaders.set("Access-Control-Allow-Headers", "Content-Type, " + TOKEN_HEADER);
            if ("true".equalsIgnoreCase(reqHeaders.getFirst("Access-Control-Request-Private-Network"))) {
                respHeaders.set("Access-Control-Allow-Private-Network", "true");
            }
        }

        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            return true;
        }

        String expected = this.sharedToken;
        if (expected != null && !expected.isEmpty()) {
            String provided = reqHeaders.getFirst(TOKEN_HEADER);
            boolean valid = provided != null
                    && MessageDigest.isEqual(
                            provided.trim().getBytes(StandardCharsets.UTF_8),
                            expected.getBytes(StandardCharsets.UTF_8));
            if (!valid) {
                sendJson(ex, 401, Map.of("ok", false, "error", "Invalid bridge token"));
                return true;
            }
        }
        return false;
    }

    private void notifyQueueChanged() {
        if (onQueueChanged != null) {
            try {
                onQueueChanged.run();
            } catch (Throwable t) {
                log.debug("onQueueChanged listener error: {}", t.getMessage());
            }
        }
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
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[2048];
        long deadlineMs = System.currentTimeMillis() + READ_TIMEOUT_MS;
        int total = 0;
        int read;
        while ((read = in.read(buf)) != -1) {
            total += read;
            if (total > MAX_BODY_BYTES) {
                throw new PayloadTooLargeException();
            }
            out.write(buf, 0, read);
            if (System.currentTimeMillis() > deadlineMs) {
                throw new IOException("Request body read timed out");
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }

    public static String sanitizeItemName(String raw, int itemId) {
        if (raw == null) {
            return "Item #" + itemId;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), MAX_ITEM_NAME_LEN));
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F || c == '<' || c == '>') {
                continue;
            }
            sb.append(c);
            if (sb.length() >= MAX_ITEM_NAME_LEN) {
                break;
            }
        }
        String cleaned = sb.toString().trim();
        return cleaned.isEmpty() ? ("Item #" + itemId) : cleaned;
    }

    public static Set<String> parseAllowedOrigins(String csv) {
        if (csv == null || csv.trim().isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String part : csv.split("[,\\s]+")) {
            String normalized = normalizeOrigin(part);
            if (normalized != null) {
                out.add(normalized);
            }
        }
        return Collections.unmodifiableSet(out);
    }

    static String normalizeOrigin(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty() || "*".equals(trimmed)) {
            return null;
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null) {
                return null;
            }
            String lowerScheme = scheme.toLowerCase(Locale.ROOT);
            if (!"http".equals(lowerScheme) && !"https".equals(lowerScheme)) {
                return null;
            }
            int port = uri.getPort();
            boolean defaultPort = ("http".equals(lowerScheme) && port == 80)
                    || ("https".equals(lowerScheme) && port == 443);
            StringBuilder sb = new StringBuilder();
            sb.append(lowerScheme).append("://").append(host.toLowerCase(Locale.ROOT));
            if (port > 0 && !defaultPort) {
                sb.append(':').append(port);
            }
            return sb.toString();
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static String safeString(String s) {
        return s == null ? "" : s;
    }
}
