package com.geterminal.net;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.geterminal.GeTerminalConfig;
import com.geterminal.model.TradeEvent;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.sun.net.httpserver.HttpServer;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import org.junit.Test;

public class SelfHostedSyncClientTest {
    private static final long TS_2026 = 1_795_848_000_123L; // 2026-11-28T06:40:00.123Z

    @Test
    public void testDisabledByDefaultAndBuildsDualSchemaPayload() {
        Gson gson = new Gson();
        SelfHostedSyncClient client = new SelfHostedSyncClient(new OkHttpClient(), gson);
        GeTerminalConfig defaultConfig = new GeTerminalConfig() {
        };

        TradeEvent sellEvent = TradeEvent.builder()
                .rsn("r umbl")
                .slot(1)
                .itemId(4151)
                .itemName("Abyssal whip")
                .state("SOLD")
                .price(1_500_000L)
                .totalQty(10L)
                .filledQty(4L)
                .spent(6_000_000L)
                .tax(120_000L)
                .timestamp(TS_2026)
                .build();

        // Off by default -> never sends network calls
        assertFalse(client.postTradeAsync(defaultConfig, sellEvent));

        JsonObject obj = gson.fromJson(client.buildPayloadJson(sellEvent), JsonObject.class);
        // Canonical GE Terminal plugin fields
        assertEquals("geterminal", obj.get("source").getAsString());
        assertEquals("r umbl", obj.get("rsn").getAsString());
        assertEquals("r umbl", obj.get("accountName").getAsString());
        assertEquals(1, obj.get("slot").getAsInt());
        assertEquals(4151, obj.get("itemId").getAsInt());
        assertEquals("Abyssal whip", obj.get("itemName").getAsString());
        assertEquals("SOLD", obj.get("state").getAsString());
        assertEquals("sell", obj.get("side").getAsString());
        assertEquals(1_500_000L, obj.get("price").getAsLong());
        assertEquals(10L, obj.get("totalQty").getAsLong());
        assertEquals(4L, obj.get("filledQty").getAsLong());
        assertEquals(6_000_000L, obj.get("spent").getAsLong());
        assertEquals(120_000L, obj.get("tax").getAsLong());
        assertEquals(TS_2026, obj.get("timestamp").getAsLong());
        assertEquals("2026-11-28T06:40:00.123Z", obj.get("occurredAt").getAsString());

        // Backward-compatible Next.js /api/trades exchange_logger fields
        assertEquals(4151, obj.get("item").getAsInt());
        assertEquals(4L, obj.get("qty").getAsLong());
        assertEquals(10L, obj.get("max").getAsLong());
        assertEquals(1_500_000L, obj.get("offer").getAsLong());
        assertEquals(5_880_000L, obj.get("worth").getAsLong());
        assertEquals("2026-11-28", obj.get("date").getAsString());
        assertEquals("06:40:00", obj.get("time").getAsString());
        assertEquals("Z", obj.get("tzOffset").getAsString());
    }

    @Test
    public void test64BitTotalsAndOsrsGeTaxRulesInSerializedPayload() {
        Gson gson = new Gson();
        SelfHostedSyncClient client = new SelfHostedSyncClient(new OkHttpClient(), gson);

        // 1. >2.147B multi-qty sell: 3x Twisted bow @ 3.5B = 10.5B gross, 5M/item cap = 15M tax
        TradeEvent megaSell = TradeEvent.builder()
                .rsn("lil rumb")
                .slot(4)
                .itemId(20997)
                .itemName("Twisted bow")
                .state("SOLD")
                .price(3_500_000_000L)
                .totalQty(3L)
                .filledQty(3L)
                .spent(10_500_000_000L)
                .tax(210_000_000L) // Deliberately uncapped 2% -> client must enforce 5M/item cap
                .timestamp(TS_2026)
                .build();
        JsonObject megaJson = gson.fromJson(client.buildPayloadJson(megaSell), JsonObject.class);
        assertEquals("sell", megaJson.get("side").getAsString());
        assertEquals(10_500_000_000L, megaJson.get("spent").getAsLong());
        assertEquals(15_000_000L, megaJson.get("tax").getAsLong());
        assertEquals(10_485_000_000L, megaJson.get("worth").getAsLong());

        // 2. Tax-exempt Old school bond (13190) -> always 0 tax
        TradeEvent bondSell = TradeEvent.builder()
                .rsn("r umbl")
                .slot(0)
                .itemId(13190)
                .itemName("Old school bond")
                .state("SOLD")
                .price(14_000_000L)
                .totalQty(2L)
                .filledQty(2L)
                .spent(28_000_000L)
                .tax(560_000L)
                .timestamp(TS_2026)
                .build();
        JsonObject bondJson = gson.fromJson(client.buildPayloadJson(bondSell), JsonObject.class);
        assertEquals(0L, bondJson.get("tax").getAsLong());
        assertEquals(28_000_000L, bondJson.get("worth").getAsLong());

        // 3. <50 GP item -> 0 tax; >=50 GP -> 2% floor auto-computed if tax=0
        TradeEvent cheapSell = TradeEvent.builder()
                .rsn("r umbl")
                .slot(2)
                .itemId(556)
                .itemName("Air rune")
                .state("SOLD")
                .price(49L)
                .totalQty(10_000L)
                .filledQty(10_000L)
                .spent(490_000L)
                .tax(0L)
                .timestamp(TS_2026)
                .build();
        JsonObject cheapJson = gson.fromJson(client.buildPayloadJson(cheapSell), JsonObject.class);
        assertEquals(0L, cheapJson.get("tax").getAsLong());
        assertEquals(490_000L, cheapJson.get("worth").getAsLong());

        // 4. Buy trade with zero spent fallback and partial cancel
        TradeEvent partialCancelBuy = TradeEvent.builder()
                .rsn("r umbl")
                .slot(3)
                .itemId(565)
                .itemName("Blood rune")
                .state("CANCELLED_BUY")
                .price(205L)
                .totalQty(5000L)
                .filledQty(2000L)
                .spent(0L) // fallback to price * filledQty
                .tax(999L) // buys must always serialize 0 tax
                .timestamp(TS_2026)
                .build();
        JsonObject buyJson = gson.fromJson(client.buildPayloadJson(partialCancelBuy), JsonObject.class);
        assertEquals("buy", buyJson.get("side").getAsString());
        assertEquals(410_000L, buyJson.get("spent").getAsLong());
        assertEquals(0L, buyJson.get("tax").getAsLong());
        assertEquals(410_000L, buyJson.get("worth").getAsLong());
        assertEquals(5000L, buyJson.get("totalQty").getAsLong());
        assertEquals(2000L, buyJson.get("filledQty").getAsLong());
    }

    @Test
    public void testGuardsRejectNonTerminalZeroQtyAndInvalidConfig() {
        Gson gson = new Gson();
        SelfHostedSyncClient client = new SelfHostedSyncClient(new OkHttpClient(), gson);
        GeTerminalConfig enabledConfig = new GeTerminalConfig() {
            @Override
            public boolean enableSelfHostedSync() {
                return true;
            }

            @Override
            public String syncEndpointUrl() {
                return "http://127.0.0.1:9/api/trades";
            }

            @Override
            public String syncBearerToken() {
                return "test-secret-token";
            }
        };

        TradeEvent inProgress = TradeEvent.builder()
                .rsn("r umbl")
                .slot(0)
                .itemId(4151)
                .itemName("Abyssal whip")
                .state("BUYING")
                .price(1_500_000L)
                .totalQty(5L)
                .filledQty(2L)
                .spent(3_000_000L)
                .tax(0L)
                .timestamp(TS_2026)
                .build();
        assertFalse(SelfHostedSyncClient.isSyncableTrade(inProgress));
        assertFalse(client.postTradeAsync(enabledConfig, inProgress));

        TradeEvent zeroCancel = TradeEvent.builder()
                .rsn("r umbl")
                .slot(0)
                .itemId(4151)
                .itemName("Abyssal whip")
                .state("CANCELLED_BUY")
                .price(1_500_000L)
                .totalQty(5L)
                .filledQty(0L)
                .spent(0L)
                .tax(0L)
                .timestamp(TS_2026)
                .build();
        assertFalse(SelfHostedSyncClient.isSyncableTrade(zeroCancel));
        assertFalse(client.postTradeAsync(enabledConfig, zeroCancel));

        TradeEvent validBuy = TradeEvent.builder()
                .rsn("r umbl")
                .slot(0)
                .itemId(4151)
                .itemName("Abyssal whip")
                .state("BOUGHT")
                .price(1_500_000L)
                .totalQty(1L)
                .filledQty(1L)
                .spent(1_500_000L)
                .tax(0L)
                .timestamp(TS_2026)
                .build();

        GeTerminalConfig malformedUrlConfig = new GeTerminalConfig() {
            @Override
            public boolean enableSelfHostedSync() {
                return true;
            }

            @Override
            public String syncEndpointUrl() {
                return "localhost:3000/api/trades"; // missing http:// scheme
            }

            @Override
            public String syncBearerToken() {
                return "test-secret-token";
            }
        };
        assertFalse(client.postTradeAsync(malformedUrlConfig, validBuy));

        // Remote cleartext HTTP must be rejected (HTTPS required for non-loopback hosts)
        GeTerminalConfig cleartextRemoteCfg = new GeTerminalConfig() {
            @Override
            public boolean enableSelfHostedSync() {
                return true;
            }

            @Override
            public String syncEndpointUrl() {
                return "http://example.com/api/trades";
            }

            @Override
            public String syncBearerToken() {
                return "test-secret-token";
            }
        };
        assertFalse(client.postTradeAsync(cleartextRemoteCfg, validBuy));

        // CRLF / invalid whitespace in bearer token must be rejected
        GeTerminalConfig invalidTokenCfg = new GeTerminalConfig() {
            @Override
            public boolean enableSelfHostedSync() {
                return true;
            }

            @Override
            public String syncEndpointUrl() {
                return "https://example.com/api/trades";
            }

            @Override
            public String syncBearerToken() {
                return "bad\r\ntoken";
            }
        };
        assertFalse(client.postTradeAsync(invalidTokenCfg, validBuy));
        client.shutdown();
    }

    @Test
    public void testRetriesTransient503AndDoesNotFollowRedirects() throws Exception {
        final AtomicInteger attempts = new AtomicInteger(0);
        final AtomicInteger redirectTargetsHit = new AtomicInteger(0);

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/flaky", exchange -> {
            int n = attempts.incrementAndGet();
            int status = n <= 2 ? 503 : 201;
            byte[] resp = (status == 201 ? "{\"ok\":true}" : "{\"error\":\"cold start\"}")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/target");
            exchange.sendResponseHeaders(301, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> {
            redirectTargetsHit.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();

        OkHttpClient okHttp = new OkHttpClient();
        SelfHostedSyncClient client = new SelfHostedSyncClient(okHttp, new Gson(), 25L, 3);
        try {
            int port = server.getAddress().getPort();
            TradeEvent event = TradeEvent.builder()
                    .rsn("r umbl")
                    .slot(0)
                    .itemId(4151)
                    .itemName("Abyssal whip")
                    .state("BOUGHT")
                    .price(1_500_000L)
                    .totalQty(1L)
                    .filledQty(1L)
                    .spent(1_500_000L)
                    .tax(0L)
                    .timestamp(TS_2026)
                    .build();

            // 1. Retries 503 twice and succeeds on 3rd attempt
            CountDownLatch retryLatch = new CountDownLatch(1);
            AtomicBoolean retryOk = new AtomicBoolean(false);
            AtomicInteger retryCode = new AtomicInteger(0);
            GeTerminalConfig flakyCfg = new GeTerminalConfig() {
                @Override
                public boolean enableSelfHostedSync() {
                    return true;
                }

                @Override
                public String syncEndpointUrl() {
                    return "http://127.0.0.1:" + port + "/flaky";
                }

                @Override
                public String syncBearerToken() {
                    return "valid-token";
                }
            };
            assertTrue(client.postTradeAsync(flakyCfg, event, (ok, code) -> {
                retryOk.set(ok);
                retryCode.set(code);
                retryLatch.countDown();
            }));
            assertTrue(retryLatch.await(5, TimeUnit.SECONDS));
            assertTrue(retryOk.get());
            assertEquals(201, retryCode.get());
            assertEquals(3, attempts.get());

            // 2. 301 redirect is NOT followed
            CountDownLatch redirLatch = new CountDownLatch(1);
            AtomicBoolean redirOk = new AtomicBoolean(true);
            AtomicInteger redirCode = new AtomicInteger(0);
            GeTerminalConfig redirCfg = new GeTerminalConfig() {
                @Override
                public boolean enableSelfHostedSync() {
                    return true;
                }

                @Override
                public String syncEndpointUrl() {
                    return "http://127.0.0.1:" + port + "/redirect";
                }

                @Override
                public String syncBearerToken() {
                    return "valid-token";
                }
            };
            assertTrue(client.postTradeAsync(redirCfg, event, (ok, code) -> {
                redirOk.set(ok);
                redirCode.set(code);
                redirLatch.countDown();
            }));
            assertTrue(redirLatch.await(5, TimeUnit.SECONDS));
            assertFalse(redirOk.get());
            assertEquals(301, redirCode.get());
            assertEquals(0, redirectTargetsHit.get());
        } finally {
            client.shutdown();
            server.stop(0);
            okHttp.dispatcher().executorService().shutdown();
            okHttp.connectionPool().evictAll();
        }
    }

    @Test
    public void testHttpClientSendsBearerTokenAndHandles201And401() throws Exception {
        final String expectedToken = "unit-test-bearer-token-12345";
        final CopyOnWriteArrayList<String> capturedBodies = new CopyOnWriteArrayList<>();
        final CopyOnWriteArrayList<String> capturedAuthHeaders = new CopyOnWriteArrayList<>();

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/trades", exchange -> {
            String auth = exchange.getRequestHeaders().getFirst("Authorization");
            capturedAuthHeaders.add(auth != null ? auth : "");
            try (InputStream in = exchange.getRequestBody()) {
                capturedBodies.add(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            boolean authorized = ("Bearer " + expectedToken).equals(auth);
            int status = authorized ? 201 : 401;
            byte[] resp = (authorized
                    ? "{\"inserted\":1,\"duplicates\":0,\"ignored\":0}"
                    : "{\"error\":\"Unauthorized\"}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, resp.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(resp);
            }
        });
        server.start();

        OkHttpClient okHttp = new OkHttpClient();
        try {
            int port = server.getAddress().getPort();
            String endpoint = "http://127.0.0.1:" + port + "/api/trades";
            Gson gson = new Gson();
            SelfHostedSyncClient client = new SelfHostedSyncClient(okHttp, gson);

            TradeEvent event = TradeEvent.builder()
                    .rsn("r umbl")
                    .slot(2)
                    .itemId(4151)
                    .itemName("Abyssal whip")
                    .state("SOLD")
                    .price(1_500_000L)
                    .totalQty(2L)
                    .filledQty(2L)
                    .spent(3_000_000L)
                    .tax(60_000L)
                    .timestamp(TS_2026)
                    .build();

            // 1. Authorized request -> HTTP 201
            CountDownLatch okLatch = new CountDownLatch(1);
            AtomicBoolean okResult = new AtomicBoolean(false);
            AtomicInteger okStatus = new AtomicInteger(0);
            GeTerminalConfig validCfg = new GeTerminalConfig() {
                @Override
                public boolean enableSelfHostedSync() {
                    return true;
                }

                @Override
                public String syncEndpointUrl() {
                    return endpoint;
                }

                @Override
                public String syncBearerToken() {
                    return expectedToken;
                }
            };

            assertTrue(client.postTradeAsync(validCfg, event, (ok, code) -> {
                okResult.set(ok);
                okStatus.set(code);
                okLatch.countDown();
            }));
            assertTrue(okLatch.await(5, TimeUnit.SECONDS));
            assertTrue(okResult.get());
            assertEquals(201, okStatus.get());
            assertEquals("Bearer " + expectedToken, capturedAuthHeaders.get(0));

            JsonObject sent = gson.fromJson(capturedBodies.get(0), JsonObject.class);
            assertNotNull(sent);
            assertEquals("r umbl", sent.get("rsn").getAsString());
            assertEquals("sell", sent.get("side").getAsString());
            assertEquals(60_000L, sent.get("tax").getAsLong());

            // 2. Wrong token -> HTTP 401 handled gracefully
            CountDownLatch unauthLatch = new CountDownLatch(1);
            AtomicBoolean unauthResult = new AtomicBoolean(true);
            AtomicInteger unauthStatus = new AtomicInteger(0);
            GeTerminalConfig badCfg = new GeTerminalConfig() {
                @Override
                public boolean enableSelfHostedSync() {
                    return true;
                }

                @Override
                public String syncEndpointUrl() {
                    return endpoint;
                }

                @Override
                public String syncBearerToken() {
                    return "wrong-token";
                }
            };

            assertTrue(client.postTradeAsync(badCfg, event, (ok, code) -> {
                unauthResult.set(ok);
                unauthStatus.set(code);
                unauthLatch.countDown();
            }));
            assertTrue(unauthLatch.await(5, TimeUnit.SECONDS));
            assertFalse(unauthResult.get());
            assertEquals(401, unauthStatus.get());
        } finally {
            server.stop(0);
            okHttp.dispatcher().executorService().shutdown();
            okHttp.connectionPool().evictAll();
        }
    }
}
