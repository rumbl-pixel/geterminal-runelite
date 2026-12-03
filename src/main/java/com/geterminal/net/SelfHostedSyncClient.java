package com.geterminal.net;

import com.geterminal.GeTerminalConfig;
import com.geterminal.model.GeTax;
import com.geterminal.model.TradeEvent;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/**
 * Optional self-hosted webhook client (off by default) compatible with Next.js POST /api/trades.
 * Enforces HTTPS for non-loopback endpoints, disables redirects, and retries transient errors with backoff.
 */
@Slf4j
public class SelfHostedSyncClient {
    public static final String SOURCE_NAME = "geterminal";
    public static final String USER_AGENT = "ge-terminal-runelite/0.1.0";

    static final int MAX_RETRIES = 4;
    static final int MAX_PENDING_RETRIES = 100;
    private static final long DEFAULT_INITIAL_RETRY_DELAY_MS = 2_000L;
    private static final long MAX_RETRY_DELAY_MS = 60_000L;

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final DateTimeFormatter UTC_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    private final OkHttpClient httpClient;
    private final Gson gson;
    private final long initialRetryDelayMs;
    private final int maxRetries;
    private final Set<Call> activeCalls = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger pendingRetryCount = new AtomicInteger(0);
    private final ScheduledExecutorService retryExecutor;

    public SelfHostedSyncClient(OkHttpClient httpClient, Gson gson) {
        this(httpClient, gson, DEFAULT_INITIAL_RETRY_DELAY_MS, MAX_RETRIES);
    }

    SelfHostedSyncClient(OkHttpClient httpClient, Gson gson, long initialRetryDelayMs, int maxRetries) {
        this.httpClient = httpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build();
        this.gson = gson;
        this.initialRetryDelayMs = Math.max(10L, initialRetryDelayMs);
        this.maxRetries = Math.max(0, maxRetries);
        this.retryExecutor = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "ge-terminal-sync-retry");
            t.setDaemon(true);
            return t;
        });
    }

    /**
     * Cancels in-flight and queued retry sync calls on plugin shutdown without closing RuneLite's shared OkHttp pools.
     */
    public void shutdown() {
        closed.set(true);
        retryExecutor.shutdownNow();
        for (Call call : activeCalls) {
            call.cancel();
        }
        activeCalls.clear();
        pendingRetryCount.set(0);
    }

    public int getPendingRetryCount() {
        return pendingRetryCount.get();
    }

    /**
     * Returns true iff the trade event represents a terminal GE fill with positive quantity.
     */
    public static boolean isSyncableTrade(TradeEvent event) {
        if (event == null || event.getFilledQty() <= 0L || event.getItemId() <= 0) {
            return false;
        }
        if (event.getSlot() < 0 || event.getSlot() > 7) {
            return false;
        }
        String state = event.getState();
        return "BOUGHT".equals(state)
                || "CANCELLED_BUY".equals(state)
                || "SOLD".equals(state)
                || "CANCELLED_SELL".equals(state);
    }

    static boolean isLoopbackHost(String host) {
        if (host == null || host.isEmpty()) {
            return false;
        }
        String h = host.trim().toLowerCase();
        return "localhost".equals(h)
                || "127.0.0.1".equals(h)
                || "::1".equals(h)
                || "[::1]".equals(h)
                || h.startsWith("127.");
    }

    private static boolean isValidBearerToken(String token) {
        if (token == null || token.isEmpty()) {
            return false;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            // Printable ASCII without whitespace/control characters (prevents CRLF/header injection)
            if (c <= 0x20 || c >= 0x7F) {
                return false;
            }
        }
        return true;
    }

    private static boolean isRetryableStatus(int code) {
        return code == 429 || (code >= 500 && code < 600);
    }

    /**
     * Build a payload containing both canonical GE Terminal plugin keys and backward-compatible
     * Exchange Logger keys accepted by Next.js POST /api/trades.
     */
    public String buildPayloadJson(TradeEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("TradeEvent must not be null");
        }
        Instant instant = Instant.ofEpochMilli(event.getTimestamp());
        String cleanRsn = (event.getRsn() != null && !event.getRsn().trim().isEmpty())
                ? event.getRsn().trim()
                : "main";
        String state = event.getState() != null ? event.getState().trim() : "";
        boolean isSell = "SOLD".equals(state) || "CANCELLED_SELL".equals(state);
        boolean isBuy = "BOUGHT".equals(state) || "CANCELLED_BUY".equals(state);
        String side = isSell ? "sell" : (isBuy ? "buy" : (state.contains("SELL") ? "sell" : "buy"));

        long price = Math.max(0L, event.getPrice());
        long filledQty = Math.max(0L, event.getFilledQty());
        long totalQty = Math.max(Math.max(0L, event.getTotalQty()), filledQty);
        long effectiveSpent = event.getSpent() > 0L
                ? event.getSpent()
                : (price > 0L && filledQty > 0L ? safeMultiply(price, filledQty) : 0L);

        long effectiveTax = 0L;
        if (isSell && filledQty > 0L) {
            long unitSell = effectiveSpent > 0L ? (effectiveSpent / filledQty) : price;
            if (unitSell <= 0L) {
                unitSell = price;
            }
            if (!GeTax.isExempt(event.getItemId(), unitSell)) {
                long rawTax = event.getTax() > 0L
                        ? event.getTax()
                        : safeTotalTax(event.getItemId(), unitSell, filledQty);
                long maxAllowedTax = safeMultiply(GeTax.TAX_CAP_PER_ITEM, filledQty);
                effectiveTax = Math.min(Math.min(rawTax, maxAllowedTax), effectiveSpent);
            }
        }

        long netWorth = isSell
                ? Math.max(0L, effectiveSpent - effectiveTax)
                : effectiveSpent;

        String cleanItemName = (event.getItemName() != null && !event.getItemName().trim().isEmpty())
                ? event.getItemName().trim()
                : ("Item #" + event.getItemId());

        JsonObject obj = new JsonObject();
        // Canonical GE Terminal plugin schema
        obj.addProperty("source", SOURCE_NAME);
        obj.addProperty("rsn", cleanRsn);
        obj.addProperty("accountName", cleanRsn);
        obj.addProperty("slot", event.getSlot());
        obj.addProperty("itemId", event.getItemId());
        obj.addProperty("itemName", cleanItemName);
        obj.addProperty("state", state);
        obj.addProperty("side", side);
        obj.addProperty("price", price);
        obj.addProperty("totalQty", totalQty);
        obj.addProperty("filledQty", filledQty);
        obj.addProperty("spent", effectiveSpent);
        obj.addProperty("tax", effectiveTax);
        obj.addProperty("timestamp", event.getTimestamp());
        obj.addProperty("occurredAt", instant.toString());

        // Backward-compatible Next.js POST /api/trades exchange_logger fields
        obj.addProperty("date", UTC_DATE.format(instant));
        obj.addProperty("time", UTC_TIME.format(instant));
        obj.addProperty("tzOffset", "Z");
        obj.addProperty("item", event.getItemId());
        obj.addProperty("qty", filledQty);
        obj.addProperty("max", totalQty);
        obj.addProperty("offer", price);
        obj.addProperty("worth", netWorth);
        return gson.toJson(obj);
    }

    /**
     * Build the signed OkHttp Request for POST /api/trades.
     * Enforces HTTPS for any non-loopback host and validates bearer token characters safely.
     */
    public Request buildRequest(String endpointUrl, String bearerToken, TradeEvent event) {
        HttpUrl parsedUrl = endpointUrl != null ? HttpUrl.parse(endpointUrl.trim()) : null;
        if (parsedUrl == null) {
            throw new IllegalArgumentException("Invalid sync endpoint URL");
        }
        if (!"https".equalsIgnoreCase(parsedUrl.scheme()) && !isLoopbackHost(parsedUrl.host())) {
            throw new IllegalArgumentException("Sync endpoint must use HTTPS for non-loopback hosts");
        }
        String token = bearerToken != null ? bearerToken.trim() : "";
        if (token.isEmpty()) {
            throw new IllegalArgumentException("Sync bearer token must not be empty");
        }
        if (!isValidBearerToken(token)) {
            throw new IllegalArgumentException("Sync bearer token contains invalid header characters");
        }
        String json = buildPayloadJson(event);
        return new Request.Builder()
                .url(parsedUrl)
                .header("Authorization", "Bearer " + token)
                .header("Content-Type", "application/json; charset=utf-8")
                .header("Accept", "application/json")
                .header("User-Agent", USER_AGENT)
                .post(RequestBody.create(JSON_MEDIA, json))
                .build();
    }

    public boolean postTradeAsync(GeTerminalConfig config, TradeEvent event) {
        return postTradeAsync(config, event, null);
    }

    public boolean postTradeAsync(
            GeTerminalConfig config,
            TradeEvent event,
            BiConsumer<Boolean, Integer> completionCallback) {
        if (closed.get() || config == null || !config.enableSelfHostedSync() || !isSyncableTrade(event)) {
            return false;
        }
        String url = config.syncEndpointUrl() != null ? config.syncEndpointUrl().trim() : "";
        String token = config.syncBearerToken() != null ? config.syncBearerToken().trim() : "";
        if (url.isEmpty() || token.isEmpty()) {
            return false;
        }

        Request req;
        try {
            req = buildRequest(url, token, event);
        } catch (IllegalArgumentException ex) {
            // Never log raw exception text from header construction to avoid leaking secrets
            log.warn("Skipping self-hosted trade sync due to invalid URL or bearer token configuration");
            return false;
        }

        enqueueAttempt(req, 0, completionCallback);
        return true;
    }

    private void enqueueAttempt(Request req, int attempt, BiConsumer<Boolean, Integer> completionCallback) {
        if (closed.get()) {
            notifyCallback(completionCallback, false, 0);
            return;
        }
        Call call = httpClient.newCall(req);
        activeCalls.add(call);
        if (closed.get()) {
            activeCalls.remove(call);
            call.cancel();
            notifyCallback(completionCallback, false, 0);
            return;
        }
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                activeCalls.remove(c);
                if (closed.get() || c.isCanceled()) {
                    notifyCallback(completionCallback, false, 0);
                    return;
                }
                if (scheduleRetryIfPossible(req, attempt, completionCallback)) {
                    log.debug("Self-hosted trade sync failed (attempt {}), retrying: {}", attempt + 1, e.getMessage());
                    return;
                }
                log.warn("Self-hosted trade sync failed after {} attempts: {}", attempt + 1, e.getMessage());
                notifyCallback(completionCallback, false, 0);
            }

            @Override
            public void onResponse(Call c, Response response) {
                activeCalls.remove(c);
                int code;
                boolean ok;
                try (Response res = response) {
                    ok = res.isSuccessful();
                    code = res.code();
                }
                if (ok) {
                    notifyCallback(completionCallback, true, code);
                    return;
                }
                if (!closed.get() && isRetryableStatus(code)
                        && scheduleRetryIfPossible(req, attempt, completionCallback)) {
                    log.debug("Self-hosted trade sync returned HTTP {} (attempt {}), retrying", code, attempt + 1);
                    return;
                }
                if (!closed.get()) {
                    log.warn("Self-hosted trade sync returned HTTP {} (attempt {})", code, attempt + 1);
                }
                notifyCallback(completionCallback, false, code);
            }
        });
    }

    private boolean scheduleRetryIfPossible(
            Request req, int attempt, BiConsumer<Boolean, Integer> completionCallback) {
        if (closed.get() || attempt >= maxRetries) {
            return false;
        }
        int currentPending = pendingRetryCount.incrementAndGet();
        if (currentPending > MAX_PENDING_RETRIES) {
            pendingRetryCount.decrementAndGet();
            log.warn("Self-hosted trade sync retry queue full ({}), dropping retry", MAX_PENDING_RETRIES);
            return false;
        }
        long shift = Math.min(attempt, 10);
        long delayMs = Math.min(MAX_RETRY_DELAY_MS, initialRetryDelayMs << shift);
        try {
            retryExecutor.schedule(() -> {
                pendingRetryCount.decrementAndGet();
                enqueueAttempt(req, attempt + 1, completionCallback);
            }, delayMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (RejectedExecutionException ex) {
            pendingRetryCount.decrementAndGet();
            return false;
        }
    }

    private static void notifyCallback(BiConsumer<Boolean, Integer> cb, boolean ok, int code) {
        if (cb == null) {
            return;
        }
        try {
            cb.accept(ok, code);
        } catch (RuntimeException ex) {
            log.debug("Self-hosted sync completion callback threw: {}", ex.getMessage());
        }
    }

    private static long safeMultiply(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static long safeTotalTax(int itemId, long unitSell, long qty) {
        try {
            return GeTax.totalTax(itemId, unitSell, qty);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }
}
