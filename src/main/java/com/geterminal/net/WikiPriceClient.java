package com.geterminal.net;

import com.geterminal.model.PriceSeries;
import com.geterminal.model.WikiItemQuote;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import lombok.extern.slf4j.Slf4j;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * Asynchronous client for the OSRS Wiki Real-Time Prices API using RuneLite's injected OkHttpClient.
 */
@Slf4j
public class WikiPriceClient {
    public static final String BASE_URL = "https://prices.runescape.wiki/api/v1/osrs";
    public static final String USER_AGENT =
            "ge-terminal-runelite/0.1.0 (RuneLite Plugin; OSRS GE Terminal; contact=geterminal-plugin)";

    private static final long TTL_5M_MS = 120_000L;
    private static final long TTL_1H_MS = 600_000L;
    private static final long BASE_BACKOFF_MS = 15_000L;
    private static final long MAX_BACKOFF_MS = 300_000L;
    private static final long SERIES_FAIL_COOLDOWN_MS = 30_000L;
    static final int MAX_SERIES_CACHE_SIZE = 96;

    public static final class MappingMeta {
        public final int id;
        public final String name;
        public final boolean members;
        public final int limit;
        public final int highAlch;

        public MappingMeta(int id, String name, boolean members, int limit, int highAlch) {
            this.id = id;
            this.name = name;
            this.members = members;
            this.limit = limit;
            this.highAlch = highAlch;
        }
    }

    public static final class LatestEntry {
        public final long high;
        public final long low;
        public final long highTime;
        public final long lowTime;

        public LatestEntry(long high, long low, long highTime, long lowTime) {
            this.high = high;
            this.low = low;
            this.highTime = highTime;
            this.lowTime = lowTime;
        }
    }

    public static final class WindowEntry {
        public final long avgHigh;
        public final long avgLow;
        public final long highVol;
        public final long lowVol;

        public WindowEntry(long avgHigh, long avgLow, long highVol, long lowVol) {
            this.avgHigh = avgHigh;
            this.avgLow = avgLow;
            this.highVol = highVol;
            this.lowVol = lowVol;
        }
    }

    private final OkHttpClient httpClient;
    private final Gson gson;
    private final String baseUrl;

    private volatile Map<Integer, MappingMeta> mapping = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, WikiItemQuote> quotes = new ConcurrentHashMap<>();
    private final Object seriesCacheLock = new Object();
    private final Map<String, PriceSeries> seriesCache = new LinkedHashMap<String, PriceSeries>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, PriceSeries> eldest) {
            return size() > MAX_SERIES_CACHE_SIZE;
        }
    };
    private final Set<String> seriesInFlight = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, Long> seriesBackoffUntilMs = new ConcurrentHashMap<>();
    private final Set<String> endpointsInFlight = ConcurrentHashMap.newKeySet();
    private final Set<Call> activeCalls = ConcurrentHashMap.newKeySet();

    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicInteger consecutiveFailures = new AtomicInteger(0);
    private final AtomicLong globalBackoffUntilMs = new AtomicLong(0L);

    private volatile Map<Integer, LatestEntry> latestCache = new HashMap<>();
    private volatile Map<Integer, WindowEntry> fiveMinCache = new HashMap<>();
    private volatile Map<Integer, WindowEntry> oneHourCache = new HashMap<>();

    public WikiPriceClient(OkHttpClient httpClient, Gson gson) {
        this(httpClient, gson, BASE_URL);
    }

    WikiPriceClient(OkHttpClient httpClient, Gson gson, String baseUrl) {
        this.httpClient = httpClient.newBuilder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
        this.gson = gson;
        this.baseUrl = baseUrl != null ? baseUrl : BASE_URL;
    }

    /**
     * Cancels all in-flight Wiki API requests without closing RuneLite's shared OkHttp pools.
     */
    public void shutdown() {
        closed.set(true);
        for (Call call : activeCalls) {
            call.cancel();
        }
        activeCalls.clear();
        endpointsInFlight.clear();
        seriesInFlight.clear();
    }

    public boolean isInBackoff(long nowMs) {
        return nowMs < globalBackoffUntilMs.get();
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures.get();
    }

    public WikiItemQuote getQuote(int itemId) {
        return quotes.get(itemId);
    }

    public PriceSeries getSeries(int itemId, String timestep) {
        String key = seriesKey(itemId, timestep);
        long now = System.currentTimeMillis();
        long ttl = ttlForTimestep(timestep);
        synchronized (seriesCacheLock) {
            PriceSeries cached = seriesCache.get(key);
            if (cached != null && cached.isExpired(now, ttl * 2L)) {
                seriesCache.remove(key);
                return null;
            }
            return cached;
        }
    }

    int getSeriesCacheSize() {
        synchronized (seriesCacheLock) {
            return seriesCache.size();
        }
    }

    void putSeriesForTest(PriceSeries series) {
        if (series == null) {
            return;
        }
        putSeries(seriesKey(series.itemId, series.timestep), series, System.currentTimeMillis());
    }

    private void putSeries(String key, PriceSeries series, long nowMs) {
        synchronized (seriesCacheLock) {
            evictExpiredSeriesLocked(nowMs);
            seriesCache.put(key, series);
        }
    }

    private void evictExpiredSeriesLocked(long nowMs) {
        Iterator<Map.Entry<String, PriceSeries>> it = seriesCache.entrySet().iterator();
        while (it.hasNext()) {
            PriceSeries s = it.next().getValue();
            if (s == null || s.isExpired(nowMs, ttlForTimestep(s.timestep) * 2L)) {
                it.remove();
            }
        }
    }

    private void pruneSeriesBackoff(long nowMs) {
        if (seriesBackoffUntilMs.size() > MAX_SERIES_CACHE_SIZE) {
            seriesBackoffUntilMs.entrySet().removeIf(e -> e.getValue() == null || nowMs >= e.getValue());
        }
    }

    private static long ttlForTimestep(String timestep) {
        return "1h".equals(timestep) ? TTL_1H_MS : TTL_5M_MS;
    }

    public List<WikiItemQuote> findQuotesByName(String query, int limit) {
        if (query == null || query.trim().isEmpty() || limit <= 0) {
            return new ArrayList<>();
        }
        String q = query.trim().toLowerCase(Locale.ROOT);
        List<WikiItemQuote> out = new ArrayList<>();
        for (WikiItemQuote quote : quotes.values()) {
            if (quote.name != null && quote.name.toLowerCase(Locale.ROOT).contains(q)) {
                out.add(quote);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

    public List<WikiItemQuote> findRadarCandidates(
            int minVol1h, long minMargin, long maxCapitalPerSlot, int limit) {
        if (limit <= 0) {
            return new ArrayList<>();
        }
        List<WikiItemQuote> candidates = new ArrayList<>();
        for (WikiItemQuote q : quotes.values()) {
            if (q.instantBuy <= 0L || q.instantSell <= 0L) {
                continue;
            }
            if (q.vol1h() < minVol1h) {
                continue;
            }
            long margin = q.netMargin();
            if (margin < minMargin) {
                continue;
            }
            if (maxCapitalPerSlot > 0L && q.instantBuy > maxCapitalPerSlot) {
                continue;
            }
            candidates.add(q);
        }
        candidates.sort(Comparator.comparingLong(WikiPriceClient::radarScore).reversed());
        if (candidates.size() > limit) {
            return new ArrayList<>(candidates.subList(0, limit));
        }
        return candidates;
    }

    private static long radarScore(WikiItemQuote q) {
        long cap = q.buyLimit > 0 ? Math.min(q.vol1h(), q.buyLimit) : q.vol1h();
        long margin = Math.max(0L, q.netMargin());
        long qty = Math.max(1L, cap);
        try {
            return Math.multiplyExact(margin, qty);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    public void refreshAllAsync() {
        refreshAllAsync(null);
    }

    public void refreshAllAsync(Runnable onQuotesUpdated) {
        if (closed.get() || isInBackoff(System.currentTimeMillis())) {
            return;
        }
        if (mapping.isEmpty()) {
            enqueueDeduplicated("/mapping", body -> {
                Map<Integer, MappingMeta> parsed = parseMapping(gson, body);
                if (!parsed.isEmpty()) {
                    mapping = parsed;
                    fetchQuotesBatch(onQuotesUpdated);
                }
            });
        } else {
            fetchQuotesBatch(onQuotesUpdated);
        }
    }

    private void fetchQuotesBatch(Runnable onQuotesUpdated) {
        enqueueDeduplicated("/latest", body -> {
            Map<Integer, LatestEntry> parsed = parseLatest(gson, body);
            if (!parsed.isEmpty()) {
                latestCache = parsed;
                rebuildQuotes();
                if (onQuotesUpdated != null) {
                    onQuotesUpdated.run();
                }
            }
        });
        enqueueDeduplicated("/5m", body -> {
            Map<Integer, WindowEntry> parsed = parseWindow(gson, body);
            if (!parsed.isEmpty()) {
                fiveMinCache = parsed;
                rebuildQuotes();
                if (onQuotesUpdated != null) {
                    onQuotesUpdated.run();
                }
            }
        });
        enqueueDeduplicated("/1h", body -> {
            Map<Integer, WindowEntry> parsed = parseWindow(gson, body);
            if (!parsed.isEmpty()) {
                oneHourCache = parsed;
                rebuildQuotes();
                if (onQuotesUpdated != null) {
                    onQuotesUpdated.run();
                }
            }
        });
    }

    public void fetchTimeseriesAsync(int itemId, String timestep, Runnable onLoaded) {
        if (closed.get() || itemId <= 0 || timestep == null || timestep.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (isInBackoff(now)) {
            return;
        }
        String key = seriesKey(itemId, timestep);
        Long blockedUntil = seriesBackoffUntilMs.get(key);
        if (blockedUntil != null && now < blockedUntil) {
            return;
        }
        PriceSeries cached;
        synchronized (seriesCacheLock) {
            cached = seriesCache.get(key);
        }
        long ttl = ttlForTimestep(timestep);
        if (cached != null && !cached.isExpired(now, ttl)) {
            return;
        }
        if (!seriesInFlight.add(key)) {
            return;
        }
        String path = "/timeseries?timestep=" + timestep + "&id=" + itemId;
        enqueueGet(path, body -> {
            try {
                long doneNow = System.currentTimeMillis();
                PriceSeries parsed = parseTimeseries(gson, itemId, timestep, body, doneNow);
                if (parsed != null) {
                    putSeries(key, parsed, doneNow);
                    seriesBackoffUntilMs.remove(key);
                    if (onLoaded != null) {
                        onLoaded.run();
                    }
                } else {
                    seriesBackoffUntilMs.put(key, doneNow + SERIES_FAIL_COOLDOWN_MS);
                    pruneSeriesBackoff(doneNow);
                }
            } finally {
                seriesInFlight.remove(key);
            }
        }, () -> {
            long failNow = System.currentTimeMillis();
            seriesBackoffUntilMs.put(key, failNow + SERIES_FAIL_COOLDOWN_MS);
            pruneSeriesBackoff(failNow);
            seriesInFlight.remove(key);
        });
    }

    private synchronized void rebuildQuotes() {
        if (mapping.isEmpty() || latestCache.isEmpty()) {
            return;
        }
        for (Map.Entry<Integer, MappingMeta> entry : mapping.entrySet()) {
            int id = entry.getKey();
            MappingMeta meta = entry.getValue();
            LatestEntry lat = latestCache.get(id);
            if (lat == null) {
                continue;
            }
            WindowEntry w5 = fiveMinCache.get(id);
            WindowEntry w1 = oneHourCache.get(id);
            WikiItemQuote quote = new WikiItemQuote(
                    id,
                    meta.name,
                    meta.members,
                    meta.limit,
                    meta.highAlch,
                    lat.high,
                    lat.low,
                    lat.highTime,
                    lat.lowTime,
                    w5 != null ? w5.highVol : 0L,
                    w5 != null ? w5.lowVol : 0L,
                    w1 != null ? w1.highVol : 0L,
                    w1 != null ? w1.lowVol : 0L,
                    w1 != null ? w1.avgHigh : 0L,
                    w1 != null ? w1.avgLow : 0L);
            quotes.put(id, quote);
        }
    }

    /**
     * Exposed for testing and offline hydration.
     */
    public void ingestOfflineJson(
            String mappingJson, String latestJson, String fiveMinJson, String oneHourJson) {
        if (mappingJson != null) mapping = parseMapping(gson, mappingJson);
        if (latestJson != null) latestCache = parseLatest(gson, latestJson);
        if (fiveMinJson != null) fiveMinCache = parseWindow(gson, fiveMinJson);
        if (oneHourJson != null) oneHourCache = parseWindow(gson, oneHourJson);
        rebuildQuotes();
    }

    public static Map<Integer, MappingMeta> parseMapping(Gson gson, String json) {
        Map<Integer, MappingMeta> out = new ConcurrentHashMap<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        JsonElement rootEl;
        try {
            rootEl = gson.fromJson(json, JsonElement.class);
        } catch (RuntimeException ex) {
            return out;
        }
        if (rootEl == null || !rootEl.isJsonArray()) {
            return out;
        }
        JsonArray arr = rootEl.getAsJsonArray();
        for (JsonElement el : arr) {
            if (el == null || !el.isJsonObject()) {
                continue;
            }
            JsonObject obj = el.getAsJsonObject();
            int id = optInt(obj, "id", 0);
            String name = optString(obj, "name", "");
            if (id <= 0 || name.isEmpty()) {
                continue;
            }
            boolean members = optBoolean(obj, "members", false);
            int limit = Math.max(0, optInt(obj, "limit", 0));
            int highAlch = Math.max(0, optInt(obj, "highalch", 0));
            out.put(id, new MappingMeta(id, name, members, limit, highAlch));
        }
        return out;
    }

    public static Map<Integer, LatestEntry> parseLatest(Gson gson, String json) {
        Map<Integer, LatestEntry> out = new HashMap<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        JsonObject data = extractDataObject(gson, json);
        if (data == null) {
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : data.entrySet()) {
            JsonElement val = entry.getValue();
            if (val == null || !val.isJsonObject()) {
                continue;
            }
            try {
                int id = Integer.parseInt(entry.getKey());
                if (id <= 0) {
                    continue;
                }
                JsonObject obj = val.getAsJsonObject();
                out.put(id, new LatestEntry(
                        Math.max(0L, optLong(obj, "high", 0L)),
                        Math.max(0L, optLong(obj, "low", 0L)),
                        Math.max(0L, optLong(obj, "highTime", 0L)),
                        Math.max(0L, optLong(obj, "lowTime", 0L))));
            } catch (NumberFormatException ignored) {
                // Skip malformed keys
            }
        }
        return out;
    }

    public static Map<Integer, WindowEntry> parseWindow(Gson gson, String json) {
        Map<Integer, WindowEntry> out = new HashMap<>();
        if (json == null || json.trim().isEmpty()) {
            return out;
        }
        JsonObject data = extractDataObject(gson, json);
        if (data == null) {
            return out;
        }
        for (Map.Entry<String, JsonElement> entry : data.entrySet()) {
            JsonElement val = entry.getValue();
            if (val == null || !val.isJsonObject()) {
                continue;
            }
            try {
                int id = Integer.parseInt(entry.getKey());
                if (id <= 0) {
                    continue;
                }
                JsonObject obj = val.getAsJsonObject();
                out.put(id, new WindowEntry(
                        Math.max(0L, optLong(obj, "avgHighPrice", 0L)),
                        Math.max(0L, optLong(obj, "avgLowPrice", 0L)),
                        Math.max(0L, optLong(obj, "highPriceVolume", 0L)),
                        Math.max(0L, optLong(obj, "lowPriceVolume", 0L))));
            } catch (NumberFormatException ignored) {
                // Skip malformed keys
            }
        }
        return out;
    }

    public static PriceSeries parseTimeseries(
            Gson gson, int itemId, String timestep, String json, long nowMs) {
        if (json == null || json.trim().isEmpty()) {
            return null;
        }
        JsonElement rootEl;
        try {
            rootEl = gson.fromJson(json, JsonElement.class);
        } catch (RuntimeException ex) {
            return null;
        }
        if (rootEl == null || !rootEl.isJsonObject()) {
            return null;
        }
        JsonObject root = rootEl.getAsJsonObject();
        if (!root.has("data") || !root.get("data").isJsonArray()) {
            return null;
        }
        JsonArray arr = root.getAsJsonArray("data");
        List<JsonObject> rows = new ArrayList<>(arr.size());
        for (JsonElement el : arr) {
            if (el != null && el.isJsonObject()) {
                rows.add(el.getAsJsonObject());
            }
        }
        int n = rows.size();
        if (n == 0) {
            return null;
        }
        long[] ts = new long[n];
        long[] highs = new long[n];
        long[] lows = new long[n];
        long[] hVols = new long[n];
        long[] lVols = new long[n];

        long lastHigh = 0L;
        long lastLow = 0L;
        for (int i = 0; i < n; i++) {
            JsonObject row = rows.get(i);
            ts[i] = Math.max(0L, optLong(row, "timestamp", 0L));
            long h = Math.max(0L, optLong(row, "avgHighPrice", 0L));
            long l = Math.max(0L, optLong(row, "avgLowPrice", 0L));
            if (h > 0L) lastHigh = h;
            if (l > 0L) lastLow = l;
            highs[i] = h > 0L ? h : lastHigh;
            lows[i] = l > 0L ? l : lastLow;
            hVols[i] = Math.max(0L, optLong(row, "highPriceVolume", 0L));
            lVols[i] = Math.max(0L, optLong(row, "lowPriceVolume", 0L));
        }
        return new PriceSeries(itemId, timestep, ts, highs, lows, hVols, lVols, nowMs);
    }

    private static JsonObject extractDataObject(Gson gson, String json) {
        try {
            JsonElement rootEl = gson.fromJson(json, JsonElement.class);
            if (rootEl == null || !rootEl.isJsonObject()) {
                return null;
            }
            JsonObject root = rootEl.getAsJsonObject();
            if (!root.has("data") || !root.get("data").isJsonObject()) {
                return null;
            }
            return root.getAsJsonObject("data");
        } catch (RuntimeException ex) {
            return null;
        }
    }

    private interface BodyHandler {
        void onBody(String body);
    }

    private void enqueueDeduplicated(String path, BodyHandler handler) {
        if (!endpointsInFlight.add(path)) {
            return;
        }
        enqueueGet(path, body -> {
            try {
                handler.onBody(body);
            } finally {
                endpointsInFlight.remove(path);
            }
        }, () -> endpointsInFlight.remove(path));
    }

    private void enqueueGet(String path, BodyHandler handler, Runnable onError) {
        if (closed.get()) {
            if (onError != null) onError.run();
            return;
        }
        Request req = new Request.Builder()
                .url(baseUrl + path)
                .header("User-Agent", USER_AGENT)
                .get()
                .build();
        Call call = httpClient.newCall(req);
        activeCalls.add(call);
        if (closed.get()) {
            activeCalls.remove(call);
            call.cancel();
            if (onError != null) onError.run();
            return;
        }
        call.enqueue(new Callback() {
            @Override
            public void onFailure(Call c, IOException e) {
                activeCalls.remove(c);
                if (!closed.get()) {
                    recordFailure();
                    log.debug("Wiki API request failed {}: {}", path, e.getMessage());
                }
                if (onError != null) onError.run();
            }

            @Override
            public void onResponse(Call c, Response response) {
                activeCalls.remove(c);
                try (Response res = response; ResponseBody body = res.body()) {
                    if (closed.get()) {
                        if (onError != null) onError.run();
                        return;
                    }
                    if (!res.isSuccessful() || body == null) {
                        recordFailure();
                        log.debug("Wiki API HTTP {} for {}", res.code(), path);
                        if (onError != null) onError.run();
                        return;
                    }
                    recordSuccess();
                    handler.onBody(body.string());
                } catch (Exception ex) {
                    if (!closed.get()) {
                        log.debug("Wiki API parse failure {}: {}", path, ex.getMessage());
                    }
                    if (onError != null) onError.run();
                }
            }
        });
    }

    private void recordSuccess() {
        consecutiveFailures.set(0);
        globalBackoffUntilMs.set(0L);
    }

    private void recordFailure() {
        int fails = consecutiveFailures.incrementAndGet();
        int shift = Math.min(fails - 1, 4);
        long delay = Math.min(MAX_BACKOFF_MS, BASE_BACKOFF_MS << shift);
        globalBackoffUntilMs.set(System.currentTimeMillis() + delay);
    }

    private static String seriesKey(int itemId, String timestep) {
        return itemId + ":" + timestep;
    }

    private static int optInt(JsonObject o, String k, int def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            return e.getAsInt();
        } catch (NumberFormatException | UnsupportedOperationException | IllegalStateException ex) {
            return def;
        }
    }

    private static long optLong(JsonObject o, String k, long def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            return e.getAsLong();
        } catch (NumberFormatException | UnsupportedOperationException | IllegalStateException ex) {
            return def;
        }
    }

    private static boolean optBoolean(JsonObject o, String k, boolean def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            return e.getAsBoolean();
        } catch (UnsupportedOperationException | IllegalStateException ex) {
            return def;
        }
    }

    private static String optString(JsonObject o, String k, String def) {
        JsonElement e = o.get(k);
        if (e == null || e.isJsonNull() || !e.isJsonPrimitive()) {
            return def;
        }
        try {
            return e.getAsString();
        } catch (UnsupportedOperationException | IllegalStateException ex) {
            return def;
        }
    }
}
