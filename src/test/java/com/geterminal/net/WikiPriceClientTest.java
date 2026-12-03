package com.geterminal.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.geterminal.model.PriceSeries;
import com.geterminal.model.WikiItemQuote;
import com.google.gson.Gson;
import com.sun.net.httpserver.HttpServer;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import org.junit.Test;

public class WikiPriceClientTest {
    @Test
    public void testOfflineJsonParsingAndRadarFiltering() {
        WikiPriceClient client = new WikiPriceClient(new OkHttpClient(), new Gson());
        String mappingJson = "["
                + "{\"id\":4151,\"name\":\"Abyssal whip\",\"members\":true,\"limit\":70,\"highalch\":72000},"
                + "{\"id\":13190,\"name\":\"Old school bond\",\"members\":true,\"limit\":100,\"highalch\":0},"
                + "{\"id\":995,\"name\":\"Coins\",\"members\":false,\"limit\":0,\"highalch\":0}"
                + "]";
        String latestJson = "{\"data\":{"
                + "\"4151\":{\"high\":1500000,\"highTime\":1700000000,\"low\":1420000,\"lowTime\":1700000000},"
                + "\"13190\":{\"high\":15100000,\"highTime\":1700000000,\"low\":14850000,\"lowTime\":1700000000}"
                + "}}";
        String windowJson = "{\"data\":{"
                + "\"4151\":{\"avgHighPrice\":1495000,\"avgLowPrice\":1425000,\"highPriceVolume\":400,\"lowPriceVolume\":350},"
                + "\"13190\":{\"avgHighPrice\":15080000,\"avgLowPrice\":14880000,\"highPriceVolume\":120,\"lowPriceVolume\":100}"
                + "}}";

        client.ingestOfflineJson(mappingJson, latestJson, windowJson, windowJson);

        WikiItemQuote whip = client.getQuote(4151);
        assertNotNull(whip);
        // 1,500,000 - 30,000 (2% tax) - 1,420,000 = 50,000
        assertEquals(50_000L, whip.netMargin());
        assertEquals(750L, whip.vol1h());

        WikiItemQuote bond = client.getQuote(13190);
        assertNotNull(bond);
        // Old school bond is tax-exempt -> 15,100,000 - 14,850,000 = 250,000
        assertEquals(250_000L, bond.netMargin());

        // Min vol 500 excludes Bond (220), maxCapital 5M includes Whip (1.42M)
        List<WikiItemQuote> radar = client.findRadarCandidates(500, 10_000L, 5_000_000L, 10);
        assertEquals(1, radar.size());
        assertEquals(4151, radar.get(0).id);

        String tsJson = "{\"data\":["
                + "{\"timestamp\":1700000000,\"avgHighPrice\":1490000,\"avgLowPrice\":1410000,\"highPriceVolume\":10,\"lowPriceVolume\":12},"
                + "{\"timestamp\":1700000300,\"avgHighPrice\":1500000,\"avgLowPrice\":1420000,\"highPriceVolume\":15,\"lowPriceVolume\":11}"
                + "]}";
        PriceSeries series = WikiPriceClient.parseTimeseries(new Gson(), 4151, "5m", tsJson, 1700000500000L);
        assertNotNull(series);
        assertEquals(2, series.highs.length);
        assertEquals(1500000L, series.highs[1]);
        assertEquals(25L, series.totalHighVolume());
    }

    @Test
    public void testMalformedPayloadsHandledSafelyWithoutThrowing() {
        Gson gson = new Gson();
        // HTML 502 page instead of JSON
        assertTrue(WikiPriceClient.parseMapping(gson, "<html>502 Bad Gateway</html>").isEmpty());
        assertTrue(WikiPriceClient.parseLatest(gson, "<html>502</html>").isEmpty());
        assertTrue(WikiPriceClient.parseWindow(gson, "[]").isEmpty());
        assertNull(WikiPriceClient.parseTimeseries(gson, 4151, "5m", "{corrupt", 1000L));

        // Wrong field types inside valid JSON objects
        String weirdLatest = "{\"data\":{"
                + "\"4151\":{\"high\":\"not-a-number\",\"low\":{},\"highTime\":null,\"lowTime\":1700000000},"
                + "\"badKey\":{\"high\":100}"
                + "}}";
        Map<Integer, WikiPriceClient.LatestEntry> latest = WikiPriceClient.parseLatest(gson, weirdLatest);
        assertEquals(1, latest.size());
        assertEquals(0L, latest.get(4151).high);
        assertEquals(0L, latest.get(4151).low);
        assertEquals(1700000000L, latest.get(4151).lowTime);

        // Null rows in timeseries data array
        String weirdTs = "{\"data\":[null,{\"timestamp\":1700000000,\"avgHighPrice\":100,\"avgLowPrice\":90}]}";
        PriceSeries ts = WikiPriceClient.parseTimeseries(gson, 4151, "5m", weirdTs, 1000L);
        assertNotNull(ts);
        assertEquals(1, ts.highs.length);
        assertEquals(100L, ts.highs[0]);
    }

    @Test
    public void testHttpErrorTriggersBackoffAndSendsDescriptiveUserAgent() throws Exception {
        AtomicReference<String> seenUa = new AtomicReference<>("");
        CountDownLatch latch = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/mapping", exchange -> {
            seenUa.set(exchange.getRequestHeaders().getFirst("User-Agent"));
            byte[] resp = "rate limited".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(429, resp.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resp);
            }
            latch.countDown();
        });
        server.start();

        OkHttpClient okHttp = new OkHttpClient();
        WikiPriceClient client = new WikiPriceClient(
                okHttp, new Gson(), "http://127.0.0.1:" + server.getAddress().getPort());
        try {
            client.refreshAllAsync();
            assertTrue(latch.await(5, TimeUnit.SECONDS));
            // Give callback a moment to record failure backoff
            long deadline = System.currentTimeMillis() + 2000L;
            while (client.getConsecutiveFailures() == 0 && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L);
            }
            assertTrue(seenUa.get().contains("ge-terminal-runelite"));
            assertTrue(client.getConsecutiveFailures() >= 1);
            assertTrue(client.isInBackoff(System.currentTimeMillis()));
        } finally {
            client.shutdown();
            server.stop(0);
            okHttp.dispatcher().executorService().shutdown();
            okHttp.connectionPool().evictAll();
        }
    }

    @Test
    public void testSeriesCacheEvictsLruBeyondMaxSize() {
        WikiPriceClient client = new WikiPriceClient(new OkHttpClient(), new Gson());
        try {
            long now = System.currentTimeMillis();
            for (int i = 1; i <= WikiPriceClient.MAX_SERIES_CACHE_SIZE + 25; i++) {
                client.putSeriesForTest(new PriceSeries(
                        i, "5m", new long[]{1000L}, new long[]{100L}, new long[]{90L},
                        new long[]{1L}, new long[]{1L}, now));
            }
            assertTrue(client.getSeriesCacheSize() <= WikiPriceClient.MAX_SERIES_CACHE_SIZE);
        } finally {
            client.shutdown();
        }
    }
}
