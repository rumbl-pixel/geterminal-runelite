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
    public void retentionByDaysPrunesOlderFlipsAndPersists() throws Exception {
        File dir = tempFolder.newFolder("ledger-days");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        long now = 1_750_000_000_000L;

        // 40 days old (should be pruned with 30-day retention)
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

        // Verify persisted to disk
        FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
        assertEquals(2, reloaded.getFlips("Zezima").size());
    }

    @Test
    public void retentionByMaxFlipsKeepsNewestN() throws Exception {
        File dir = tempFolder.newFolder("ledger-max");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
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
    }

    @Test
    public void retentionUnlimitedZeroPreservesAllFlips() throws Exception {
        File dir = tempFolder.newFolder("ledger-unlimited");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        long now = 1_750_000_000_000L;

        recordFlip(engine, "Hoarder", 4151, "Abyssal whip", 1_500_000L, 1_600_000L,
                now - 500L * FlipLogEngine.ONE_DAY_MS, now - 499L * FlipLogEngine.ONE_DAY_MS);
        recordFlip(engine, "Hoarder", 4151, "Abyssal whip", 1_510_000L, 1_610_000L,
                now - 2L * FlipLogEngine.ONE_DAY_MS, now - FlipLogEngine.ONE_DAY_MS);

        int pruned = engine.applyRetention("Hoarder", 0, 0, now);
        assertEquals(0, pruned);
        assertEquals(2, engine.getFlips("Hoarder").size());
    }

    @Test
    public void importFlippingUtilitiesJsonIngestsAndDeduplicates() throws Exception {
        File dir = tempFolder.newFolder("ledger-import");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);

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
                + "            \"price\": 1500000,\n"
                + "            \"currentQuantityInTrade\": 2,\n"
                + "            \"spent\": 3000000,\n"
                + "            \"time\": 1740000100000\n"
                + "          },\n"
                + "          {\n"
                + "            \"id\": 4151,\n"
                + "            \"state\": \"SOLD\",\n"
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
        int secondImport = engine.importFlippingUtilitiesJson("Zezima", fuJson);
        assertEquals(0, secondImport);
        assertEquals(1, engine.getFlips("Zezima").size());

        // Reload from disk and re-import to verify dedup keys persisted
        FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
        assertEquals(0, reloaded.importFlippingUtilitiesJson("Zezima", fuJson));
        assertEquals(1, reloaded.getFlips("Zezima").size());
    }

    @Test
    public void importInvalidJsonReturnsZeroSafely() throws Exception {
        File dir = tempFolder.newFolder("ledger-invalid");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", "{not-valid-json"));
        assertEquals(0, engine.importFlippingUtilitiesJson("Zezima", ""));
        assertTrue(engine.getFlips("Zezima").isEmpty());
    }
}
