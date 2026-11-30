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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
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
 */
@Slf4j
public class SelfHostedSyncClient {
    public static final String SOURCE_NAME = "geterminal";
    public static final String USER_AGENT = "ge-terminal-runelite/0.1.0";

    private static final MediaType JSON_MEDIA = MediaType.parse("application/json; charset=utf-8");
    private static final DateTimeFormatter UTC_DATE =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter UTC_TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneOffset.UTC);

    private final OkHttpClient httpClient;
    private final Gson gson;
    private final Set<Call> activeCalls = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean closed = new AtomicBoolean(false);

    public SelfHostedSyncClient(OkHttpClient httpClient, Gson gson) {
        this.httpClient = httpClient.newBuilder()
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
        this.gson = gson;
    }

    /**
     * Cancels in-flight sync calls on plugin shutdown without shutting down RuneLite's shared OkHttp pools.
     */
    public void shutdown() {
        closed.set(true);
        for (Call call : activeCalls) {
            call.cancel();
        }
        activeCalls.clear();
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
     */
    public Request buildRequest(String endpointUrl, String bearerToken, TradeEvent event) {
        HttpUrl parsedUrl = endpointUrl != null ? HttpUrl.parse(endpointUrl.trim()) : null;
        if (parsedUrl == null) {
            throw new IllegalArgumentException("Invalid sync endpoint URL");
        }
        String token = bearerToken != null ? bearerToken.trim() : "";
        if (token.isEmpty()) {
            throw new IllegalArgumentException("Sync bearer token must not be empty");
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
            log.warn("Skipping self-hosted trade sync due to invalid configuration: {}", ex.getMessage());
            return false;
        }

        Call call = httpClient.newCall(req);
        activeCalls.add(call);
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                activeCalls.remove(c);
                if (!closed.get()) {
                    log.warn("Self-hosted trade sync failed: {}", e.getMessage());
                }
                notifyCallback(completionCallback, false, 0);
            }

            @Override
            public void onResponse(Call c, Response response) {
                activeCalls.remove(c);
                try (Response res = response) {
                    boolean ok = res.isSuccessful();
                    int code = res.code();
                    if (!ok && !closed.get()) {
                        log.warn("Self-hosted trade sync returned HTTP {}", code);
                    }
                    notifyCallback(completionCallback, ok, code);
                }
            }
        });
        return true;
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
