package com.geterminal.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import java.io.File;
import java.util.List;
import net.runelite.api.GrandExchangeOfferState;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FlipLogHistoryRetentionTest {
    @Rule
    public TemporaryFolder tempFolder = new TemporaryFolder();

    private void recordFlip(
            FlipLogEngine engine, String rsn, int itemId, String name, long buy, long sell, long buyMs, long sellMs) {
        engine.onOfferChanged(rsn, 0, itemId, name, GrandExchangeOfferState.BOUGHT, buy, 1, 1, buy, buyMs);
        engine.onOfferChanged(rsn, 0, itemId, name, GrandExchangeOfferState.SOLD, sell, 1, 1, sell, sellMs);
    }

    @Test
    public void retentionByDaysPrunesOlderFlipsAndStaleOpenLotsAndPersists() throws Exception {
        File dir = tempFolder.newFolder("ledger-days");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            long now = 1_750_000_000_000L;

            // Stale unmatched open buy lot 45 days old (should be pruned by 30-day retention)
            engine.onOfferChanged(
                    "Zezima", 3, 565, "Blood rune",
                    GrandExchangeOfferState.BOUGHT, 200L, 100, 100, 20_000L, now - 45L * FlipLogEngine.ONE_DAY_MS);

            // 40 days old flip (should be pruned with 30-day retention)
            recordFlip(engine, "Zezima", 4151, "Abyssal whip", 1_500_000L, 1_600_000L,
                    now - 41L * FlipLogEngine.ONE_DAY_MS, now - 40L * FlipLogEngine.ONE_DAY_MS);
            // 10 days old (should be kept)
            recordFlip(engine, "Zezima", 4151, "Abyssal whip", 1_520_000L, 1_620_000L,
                    now - 11L * FlipLogEngine.ONE_DAY_MS, now - 10L * FlipLogEngine.ONE_DAY_MS);
            // 1 day old (should be kept)
            recordFlip(engine, "Zezima", 4151, "Abyssal whip", 1_540_000L, 1_640_000L,
                    now - 2L * FlipLogEngine.ONE_DAY_MS, now - FlipLogEngine.ONE_DAY_MS);

            int pruned = engine.applyRetention("Zezima", 30, 0, now);
            assertEquals(1, pruned);
            assertEquals(2, engine.getFlips("Zezima").size());
            assertTrue(engine.getOpenLots("Zezima").isEmpty());

            engine.flush();

            // Verify persisted to disk
            FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
            try {
                assertEquals(2, reloaded.getFlips("Zezima").size());
                assertTrue(reloaded.getOpenLots("Zezima").isEmpty());
            } finally {
                reloaded.shutdown();
            }
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void retentionByMaxFlipsKeepsNewestN() throws Exception {
        File dir = tempFolder.newFolder("ledger-max");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            long base = 1_750_000_000_000L;

            for (int i = 0; i < 5; i++) {
                long buyMs = base + i * 100_000L;
                long sellMs = buyMs + 300_000L;
                recordFlip(engine, "Trader", 4151, "Abyssal whip",
                        1_500_000L + i * 1_000L, 1_600_000L + i * 1_000L, buyMs, sellMs);
            }

            int pruned = engine.applyRetention("Trader", 0, 2, base + 2_000_000L);
            assertEquals(3, pruned);
            List<FlipRecord> remaining = engine.getFlips("Trader");
            assertEquals(2, remaining.size());
            // getFlips returns newest first
            assertEquals(1_604_000L, remaining.get(0).sellUnitPrice);
            assertEquals(1_603_000L, remaining.get(1).sellUnitPrice);
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void retentionUnlimitedZeroPreservesAllFlips() throws Exception {
        File dir = tempFolder.newFolder("ledger-unlimited");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        try {
            long now = 1_750_000_000_000L;

            recordFlip(engine, "Hoarder", 4151, "Abyssal whip", 1_500_000L, 1_600_000L,
                    now - 500L * FlipLogEngine.ONE_DAY_MS, now - 499L * FlipLogEngine.ONE_DAY_MS);
            recordFlip(engine, "Hoarder", 4151, "Abyssal whip", 1_510_000L, 1_610_000L,
                    now - 2L * FlipLogEngine.ONE_DAY_MS, now - FlipLogEngine.ONE_DAY_MS);

            int pruned = engine.applyRetention("Hoarder", 0, 0, now);
            assertEquals(0, pruned);
            assertEquals(2, engine.getFlips("Hoarder").size());
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void importFlippingUtilitiesJsonIngestsAndDeduplicates() throws Exception {
        File dir = tempFolder.newFolder("ledger-import");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            String fuJson = "{\n"
                    + "  \"tradesForAccount\": [\n"
                    + "    {\n"
                    + "      \"itemId\": 4151,\n"
                    + "      \"itemName\": \"Abyssal whip\",\n"
                    + "      \"history\": {\n"
                    + "        \"standardisedOffers\": [\n"
                    + "          {\n"
                    + "            \"id\": 4151,\n"
                    + "            \"state\": \"BUYING\",\n"
                    + "            \"price\": 1500000,\n"
                    + "            \"currentQuantityInTrade\": 1,\n"
                    + "            \"time\": 1740000000000\n"
                    + "          },\n"
                    + "          {\n"
                    + "            \"id\": 4151,\n"
                    + "            \"state\": \"BOUGHT\",\n"
                    + "            \"slot\": 0,\n"
                    + "            \"price\": 1500000,\n"
                    + "            \"currentQuantityInTrade\": 2,\n"
                    + "            \"spent\": 3000000,\n"
                    + "            \"time\": 1740000100000\n"
                    + "          },\n"
                    + "          {\n"
                    + "            \"id\": 4151,\n"
                    + "            \"state\": \"SOLD\",\n"
                    + "            \"slot\": 1,\n"
                    + "            \"price\": 1600000,\n"
                    + "            \"currentQuantityInTrade\": 2,\n"
                    + "            \"spent\": 3200000,\n"
                    + "            \"time\": 1740000500000\n"
                    + "          }\n"
                    + "        ]\n"
                    + "      }\n"
                    + "    }\n"
                    + "  ]\n"
                    + "}";

            int firstImport = engine.importFlippingUtilitiesJson("Zezima", fuJson);
            assertEquals(2, firstImport);

            List<FlipRecord> flips = engine.getFlips("Zezima");
            assertEquals(1, flips.size());
            FlipRecord flip = flips.get(0);
            assertEquals(4151, flip.itemId);
            assertEquals("Abyssal whip", flip.itemName);
            assertEquals(2, flip.quantity);
            assertEquals(1_500_000L, flip.buyUnitPrice);
            assertEquals(1_600_000L, flip.sellUnitPrice);
            assertTrue(flip.netProfit > 0L);

            // Re-importing the exact same JSON must deduplicate completely
            assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", fuJson));
            assertEquals(1, engine.getFlips("Zezima").size());

            engine.flush();

            // Reload from disk and re-import to verify dedup keys persisted
            FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
            try {
                assertEquals(0, reloaded.importFlippingUtilitiesJson("Zezima", fuJson));
                assertEquals(1, reloaded.getFlips("Zezima").size());
            } finally {
                reloaded.shutdown();
            }
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void importCompressedFlippingUtilitiesKeysMissingTimestampAndCrossDedup() throws Exception {
        File dir = tempFolder.newFolder("ledger-compressed");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            // Record a live buy at t = 1_750_000_000_000L in slot 2
            long liveBuyTs = 1_750_000_000_000L;
            engine.onOfferChanged(
                    "Zezima", 2, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_550_000L, 1, 1, 1_550_000L, liveBuyTs);

            // Compressed FU JSON:
            // - Uses "st" for state, "s" for slot int, "b" for buy bool, "cQIT", "p", "t", "tS"
            // - Includes an offer missing timestamp (must be skipped!)
            // - Includes a historical sell BEFORE liveBuyTs (must NOT match newer live open lot!)
            // - Includes a duplicate of the live buy (within 1s -> must be cross-deduped!)
            // - Includes both history.compressedOfferList AND redundant offers array (must NOT double-read!)
            String compressedJson = "{\n"
                    + "  \"tradesForAccount\": [\n"
                    + "    {\n"
                    + "      \"itemId\": 4151,\n"
                    + "      \"itemName\": \"Abyssal whip\",\n"
                    + "      \"history\": {\n"
                    + "        \"compressedOfferList\": [\n"
                    + "          {\"id\":4151,\"b\":true,\"st\":\"BOUGHT\",\"s\":0,\"p\":1400000,\"cQIT\":2,\"tS\":2800000,\"t\":1740000100},\n"
                    + "          {\"id\":4151,\"b\":false,\"st\":\"SOLD\",\"s\":1,\"p\":1500000,\"cQIT\":2,\"tS\":3000000,\"t\":1740000500},\n"
                    + "          {\"id\":4151,\"b\":false,\"st\":\"SOLD\",\"s\":4,\"p\":1520000,\"cQIT\":1,\"tS\":1520000,\"t\":1740000900},\n"
                    + "          {\"id\":4151,\"b\":true,\"st\":\"BOUGHT\",\"s\":2,\"p\":1550000,\"cQIT\":1,\"tS\":1550000,\"t\":" + (liveBuyTs + 500L) + "},\n"
                    + "          {\"id\":4151,\"b\":true,\"st\":\"BOUGHT\",\"s\":5,\"p\":1500000,\"cQIT\":1}\n"
                    + "        ]\n"
                    + "      },\n"
                    + "      \"offers\": [\n"
                    + "        {\"id\":4151,\"state\":\"BOUGHT\",\"slot\":6,\"price\":1450000,\"quantity\":1,\"time\":1740000200000}\n"
                    + "      ]\n"
                    + "    }\n"
                    + "  ]\n"
                    + "}";

            // Expected imported: compressed buy (2) + compressed sell (2) + unmatched historical sell (1) = 3
            // Skipped: duplicate of live buy, missing-timestamp buy, redundant top-level offers array
            int imported = engine.importFlippingUtilitiesJson("Zezima", compressedJson);
            assertEquals(3, imported);

            // Exactly 1 completed flip (the 2x compressed buy->sell); unmatched historical sell did NOT match newer live buy!
            List<FlipRecord> flips = engine.getFlips("Zezima");
            assertEquals(1, flips.size());
            assertEquals(2, flips.get(0).quantity);
            assertEquals(1_400_000L, flips.get(0).buyUnitPrice);
            assertEquals(1_500_000L, flips.get(0).sellUnitPrice);

            // The newer live open lot must still be intact (remainingQty == 1)
            assertEquals(1, engine.getOpenLots("Zezima").size());
            assertEquals(1_550_000L, engine.getOpenLots("Zezima").get(0).unitPrice);

            // Re-importing must remain 100% idempotent (0 new imports)
            assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", compressedJson));
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void importInvalidJsonReturnsZeroSafely() throws Exception {
        File dir = tempFolder.newFolder("ledger-invalid");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        try {
            assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", "{not-valid-json"));
            assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", ""));
            assertTrue(engine.getFlips("Zezima").isEmpty());
        } finally {
            engine.shutdown();
        }
    }
}
