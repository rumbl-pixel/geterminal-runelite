package com.geterminal.model;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.google.gson.Gson;
import java.io.File;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import net.runelite.api.GrandExchangeOfferState;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class FlipLogEngineTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void testFifoPartialMatchingAndMultiRsnPersistence() throws Exception {
        File dir = tmp.newFolder("ledger");
        Gson gson = new Gson();
        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            long t0 = 1_700_000_000_000L;
            // Account 1: Buy 10 @ 1,000,000 each
            Optional<TradeEvent> buyEv = engine.onOfferChanged(
                    "r umbl", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_000_000L, 10, 10, 10_000_000L, t0);
            assertTrue(buyEv.isPresent());
            assertEquals(0L, buyEv.get().getTax());

            // Account 2: Separate isolated RSN
            engine.onOfferChanged(
                    "lil rumb", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_200_000L, 2, 2, 2_400_000L, t0 + 1_000L);

            // Partial sell on r umbl: sell 4 @ 1,100,000 each (2% tax = 22,000/ea = 88,000 total)
            Optional<TradeEvent> sellEv = engine.onOfferChanged(
                    "r umbl", 1, 4151, "Abyssal whip",
                    GrandExchangeOfferState.CANCELLED_SELL, 1_100_000L, 10, 4, 4_400_000L, t0 + 300_000L);
            assertTrue(sellEv.isPresent());
            assertEquals(88_000L, sellEv.get().getTax());

            List<FlipRecord> rUmblFlips = engine.getFlips("r umbl");
            assertEquals(1, rUmblFlips.size());
            assertEquals(4, rUmblFlips.get(0).quantity);
            assertEquals(312_000L, rUmblFlips.get(0).netProfit);
            assertFalse(rUmblFlips.get(0).marginCheck);

            // Remaining open lot quantity should be 6 on r umbl and 2 on lil rumb
            assertEquals(1, engine.getOpenLots("r umbl").size());
            assertEquals(6, engine.getOpenLots("r umbl").get(0).remainingQty);
            assertEquals(1, engine.getOpenLots("lil rumb").size());
            assertEquals(2, engine.getOpenLots("lil rumb").get(0).remainingQty);

            engine.flush();

            // Reload fresh instance from disk JSON to verify persistence
            FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
            try {
                assertTrue(reloaded.listKnownRsns().contains("r umbl"));
                assertTrue(reloaded.listKnownRsns().contains("lil rumb"));
                assertEquals(1, reloaded.getFlips("r umbl").size());
                assertEquals(6, reloaded.getOpenLots("r umbl").get(0).remainingQty);
                assertTrue(Files.exists(new File(dir, "r_umbl.json").toPath()));
            } finally {
                reloaded.shutdown();
            }
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void testPersistedFingerprintsPreventRelogDuplicatesAndHydrateLiveSlots() throws Exception {
        File dir = tmp.newFolder("relog");
        Gson gson = new Gson();
        long t0 = 1_700_000_000_000L;

        FlipLogEngine firstSession = new FlipLogEngine(dir, gson);
        try {
            assertTrue(firstSession.onOfferChanged(
                    "TraderOne", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_500_000L, 2, 2, 3_000_000L, t0).isPresent());
            assertTrue(firstSession.onOfferChanged(
                    "TraderOne", 1, 4151, "Abyssal whip",
                    GrandExchangeOfferState.SOLD, 1_600_000L, 1, 1, 1_600_000L, t0 + 300_000L).isPresent());
        } finally {
            firstSession.shutdown();
        }

        // Simulate RuneLite restart with uncollected BOUGHT in slot 0 and SOLD in slot 1
        FlipLogEngine restarted = new FlipLogEngine(dir, gson);
        try {
            assertFalse(restarted.onOfferChanged(
                    "TraderOne", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_500_000L, 2, 2, 3_000_000L, t0 + 900_000L).isPresent());
            assertFalse(restarted.onOfferChanged(
                    "TraderOne", 1, 4151, "Abyssal whip",
                    GrandExchangeOfferState.SOLD, 1_600_000L, 1, 1, 1_600_000L, t0 + 900_000L).isPresent());

            // Must still have exactly 1 flip and 1 remaining open lot (no double-counting!)
            assertEquals(1, restarted.getFlips("TraderOne").size());
            assertEquals(1, restarted.getOpenLots("TraderOne").size());
            assertEquals(1, restarted.getOpenLots("TraderOne").get(0).remainingQty);

            // Hydrating an active BUYING offer on login populates live slots immediately without creating trades
            restarted.hydrateLiveSlot(
                    "TraderOne", 2, 565, "Blood rune",
                    GrandExchangeOfferState.BUYING, 200L, 5000, 1200, 240_000L, t0 + 905_000L);
            SlotSnapshot[] slots = restarted.getSlots("TraderOne");
            assertFalse(slots[2].isEmpty());
            assertEquals(565, slots[2].itemId);
            assertEquals(1200, slots[2].filledQty);
            assertEquals(1, restarted.getOpenLots("TraderOne").size());
        } finally {
            restarted.shutdown();
        }
    }

    @Test
    public void testCaseInsensitiveRsnLedgerCachingAvoidsWindowsThrashAndUpdatesKpiCache() throws Exception {
        File dir = tmp.newFolder("case-rsn");
        Gson gson = new Gson();
        long t0 = 1_700_000_000_000L;

        FlipLogEngine engine = new FlipLogEngine(dir, gson);
        try {
            // Seed under lowercase RSN (e.g., imported from zezima.json before login)
            engine.onOfferChanged(
                    "zezima", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_500_000L, 1, 1, 1_500_000L, t0);
            engine.onOfferChanged(
                    "zezima", 1, 4151, "Abyssal whip",
                    GrandExchangeOfferState.SOLD, 1_600_000L, 1, 1, 1_600_000L, t0 + 300_000L);
            engine.flush();
        } finally {
            engine.shutdown();
        }

        // Reload and access with mixed/upper casing ("Zezima" / "ZEZIMA")
        FlipLogEngine reloaded = new FlipLogEngine(dir, gson);
        try {
            assertEquals(1, reloaded.listKnownRsns().size());
            assertEquals(1, reloaded.getFlips("Zezima").size());
            assertEquals(1, reloaded.getWinsExclMc("ZEZIMA"));
            assertEquals(100.0, reloaded.getWinRatePctExclMc("Zezima"), 0.001);
            long expectedProfit = reloaded.getFlips("Zezima").get(0).netProfit;
            assertEquals(expectedProfit, reloaded.getDailyPnl("Zezima", t0 + 600_000L));
            assertEquals(expectedProfit, reloaded.getWeeklyPnl("ZEZIMA", t0 + 600_000L));
            // Accessing with different case must NOT duplicate RSN entries in listKnownRsns
            assertEquals(1, reloaded.listKnownRsns().size());

            // Toggle margin check invalidates KPI cache immediately
            String flipId = reloaded.getFlips("Zezima").get(0).id;
            assertTrue(reloaded.toggleMarginCheck("Zezima", flipId));
            assertEquals(0, reloaded.getTotalFlipsExclMc("Zezima"));
            assertEquals(0, reloaded.getWinsExclMc("Zezima"));
        } finally {
            reloaded.shutdown();
        }
    }

    @Test
    public void testAutoMarginCheckTagExcludesFromWinRateAndZeroQtyCancelIgnored() throws Exception {
        File dir = tmp.newFolder("mc");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        try {
            long t0 = 1_700_000_000_000L;

            // Zero-qty cancel does not produce trade event or lot
            assertFalse(engine.onOfferChanged(
                    "r umbl", 0, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.CANCELLED_BUY, 2600L, 1000, 0, 0L, t0).isPresent());

            // Quick 1-item margin check within 2 minutes (loss on check)
            engine.onOfferChanged(
                    "r umbl", 1, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.BOUGHT, 2777L, 1, 1, 2777L, t0 + 10_000L);
            engine.onOfferChanged(
                    "r umbl", 1, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.SOLD, 2620L, 1, 1, 2620L, t0 + 25_000L);

            // Duplicate replay of exact same terminal state should be ignored
            assertFalse(engine.onOfferChanged(
                    "r umbl", 1, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.SOLD, 2620L, 1, 1, 2620L, t0 + 26_000L).isPresent());

            // Real winning flip
            engine.onOfferChanged(
                    "r umbl", 2, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.BOUGHT, 2620L, 500, 500, 1_310_000L, t0 + 60_000L);
            engine.onOfferChanged(
                    "r umbl", 2, 21946, "Diamond dragon bolts (e)",
                    GrandExchangeOfferState.SOLD, 2777L, 500, 500, 1_388_500L, t0 + 600_000L);

            List<FlipRecord> flips = engine.getFlips("r umbl");
            assertEquals(2, flips.size());
            assertEquals(1, engine.getTotalFlipsExclMc("r umbl"));
            assertEquals(1, engine.getWinsExclMc("r umbl"));
            assertEquals(100.0, engine.getWinRatePctExclMc("r umbl"), 0.001);

            // Rolling 4h buy limit should reflect 1 + 500 = 501 bought within 4h window
            assertEquals(501, engine.getBuyLimitUsed4h("r umbl", 21946, t0 + 700_000L));
            // After 5 hours, 4h rolling usage drops back to 0
            assertEquals(0, engine.getBuyLimitUsed4h("r umbl", 21946, t0 + 5L * 3_600_000L));
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void testCorruptJsonRecoveryAndAtomicWriteLeavesNoTmp() throws Exception {
        File dir = tmp.newFolder("corrupt");
        File badFile = new File(dir, "r_umbl.json");
        Files.writeString(badFile.toPath(), "{not valid json!!!");

        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        try {
            // Should recover cleanly without throwing JsonSyntaxException
            assertEquals(0, engine.getFlips("r umbl").size());

            // Corrupt file should have been moved aside to a .corrupt.* backup
            File[] backups = dir.listFiles((d, name) -> name.startsWith("r_umbl.json.corrupt."));
            assertTrue(backups != null && backups.length == 1);

            // Subsequent write should succeed atomically with no leftover .tmp file
            long t0 = 1_700_000_000_000L;
            assertTrue(engine.onOfferChanged(
                    "r umbl", 0, 4151, "Abyssal whip",
                    GrandExchangeOfferState.BOUGHT, 1_500_000L, 1, 1, 1_500_000L, t0).isPresent());
            engine.flush();
            assertTrue(Files.exists(badFile.toPath()));
            assertFalse(Files.exists(new File(dir, "r_umbl.json.tmp").toPath()));
        } finally {
            engine.shutdown();
        }
    }

    @Test
    public void testRsnFilenameSanitization() {
        assertEquals("r_umbl", FlipLogEngine.sanitizeRsnFilename("r umbl"));
        assertEquals("rsn_CON", FlipLogEngine.sanitizeRsnFilename("CON"));
        assertEquals("rsn_nul", FlipLogEngine.sanitizeRsnFilename("nul"));
        String traversal = FlipLogEngine.sanitizeRsnFilename("../../evil");
        assertFalse(traversal.contains("/"));
        assertFalse(traversal.contains("\\"));
        assertFalse(traversal.contains(".."));
        assertTrue(FlipLogEngine.sanitizeRsnFilename("???").startsWith("rsn_"));
    }

    @Test
    public void testPartialSingleItemSellOfBulkLotIsNotMarginCheckAndGpHrEdgeCases() throws Exception {
        File dir = tmp.newFolder("bulk");
        FlipLogEngine engine = new FlipLogEngine(dir, new Gson());
        try {
            long t0 = 1_700_000_000_000L;

            // Buy 100 items, then partial-sell 1 item within 30 seconds -> NOT a 1-item margin check
            engine.onOfferChanged(
                    "r umbl", 0, 565, "Blood rune",
                    GrandExchangeOfferState.BOUGHT, 200L, 100, 100, 20_000L, t0);
            engine.onOfferChanged(
                    "r umbl", 1, 565, "Blood rune",
                    GrandExchangeOfferState.CANCELLED_SELL, 220L, 100, 1, 220L, t0 + 30_000L);

            List<FlipRecord> flips = engine.getFlips("r umbl");
            assertEquals(1, flips.size());
            assertFalse(flips.get(0).marginCheck);
            assertEquals(1, engine.getTotalFlipsExclMc("r umbl"));

            // GP/hr edge cases: 0ms and <60s return 0; 1 hour returns exact session P&L
            assertEquals(0L, engine.getActiveGpPerHour("r umbl", t0, 0L));
            assertEquals(0L, engine.getActiveGpPerHour("r umbl", t0, 59_999L));
            assertEquals(flips.get(0).netProfit, engine.getActiveGpPerHour("r umbl", t0, 3_600_000L));
        } finally {
            engine.shutdown();
        }
    }
}
