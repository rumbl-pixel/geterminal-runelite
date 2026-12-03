package com.geterminal.model;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.GrandExchangeOfferState;

/**
 * Multi-RSN local-first FIFO flip ledger, 4h buy-limit tracker, and 8-slot GE monitor.
 */
@Slf4j
public class FlipLogEngine {
    public static final long FOUR_HOURS_MS = 4L * 3_600_000L;
    public static final long ONE_DAY_MS = 24L * 3_600_000L;
    public static final long ONE_WEEK_MS = 7L * ONE_DAY_MS;
    public static final long MARGIN_CHECK_MAX_AGE_MS = 120_000L;
    public static final double STALE_FILL_MULTIPLIER = 1.5;
    public static final long DEFAULT_MEDIAN_FILL_MS = 60L * 60_000L;

    static final int MAX_IMPORTED_KEYS_DEFAULT = 50_000;
    private static final long LIVE_IMPORT_FUZZY_WINDOW_MS = 5_000L;
    private static final Pattern WINDOWS_RESERVED_NAME =
            Pattern.compile("^(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$");
    private static final int MAX_RSN_FILENAME_LEN = 64;

    private static final class KpiCache {
        boolean countsValid;
        int winsExclMc;
        int totalFlipsExclMc;

        boolean sessionValid;
        long sessionSinceMs;
        long sessionPnl;

        boolean dailyValid;
        long dailyCachedAtMs;
        long dailyValidUntilMs;
        long dailyPnl;

        boolean weeklyValid;
        long weeklyCachedAtMs;
        long weeklyValidUntilMs;
        long weeklyPnl;
    }

    private final File storageDir;
    private final Gson gson;
    private final boolean asyncPersistence;
    private final Map<String, RsnLedgerState> ledgers = new HashMap<>();
    private final Map<String, SlotSnapshot[]> liveSlots = new HashMap<>();
    private final Map<String, KpiCache> kpiCaches = new HashMap<>();

    private final ExecutorService saveExecutor;
    private final ConcurrentHashMap<String, RsnLedgerState> pendingSaves = new ConcurrentHashMap<>();
    private final Set<String> scheduledSaveKeys = ConcurrentHashMap.newKeySet();
    private volatile boolean closed = false;

    public FlipLogEngine(File storageDir, Gson gson) {
        this(storageDir, gson, true);
    }

    public FlipLogEngine(File storageDir, Gson gson, boolean asyncPersistence) {
        this.storageDir = storageDir;
        this.gson = gson;
        this.asyncPersistence = asyncPersistence;
        if (asyncPersistence) {
            this.saveExecutor = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "ge-terminal-ledger-io");
                t.setDaemon(true);
                return t;
            });
        } else {
            this.saveExecutor = null;
        }
        loadAllExisting();
    }

    /**
     * Blocks briefly until all queued background ledger writes have flushed to disk.
     */
    public void flush() {
        if (!asyncPersistence || saveExecutor == null || saveExecutor.isShutdown()) {
            return;
        }
        // Drain any remaining keys in case a submit is in flight
        try {
            Future<?> barrier = saveExecutor.submit(() -> {
                for (String key : new ArrayList<>(pendingSaves.keySet())) {
                    RsnLedgerState snap = pendingSaves.remove(key);
                    if (snap != null) {
                        writeLedgerAtomically(snap);
                    }
                }
            });
            barrier.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException | RejectedExecutionException ex) {
            log.debug("Ledger flush wait interrupted/failed: {}", ex.getMessage());
        }
    }

    /**
     * Flushes pending ledger writes and shuts down the background persistence executor cleanly.
     */
    public void shutdown() {
        flush();
        closed = true;
        if (saveExecutor != null) {
            saveExecutor.shutdown();
            try {
                if (!saveExecutor.awaitTermination(5, TimeUnit.SECONDS)) {
                    saveExecutor.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                saveExecutor.shutdownNow();
            }
        }
    }

    /**
     * Hydrates a live GE slot snapshot on login/startup without emitting duplicate trades for
     * already-terminal offers sitting uncollected in the Grand Exchange.
     */
    public synchronized void hydrateLiveSlot(
            String rsn,
            int slot,
            int itemId,
            String itemName,
            GrandExchangeOfferState state,
            long price,
            int totalQty,
            int filledQty,
            long spent,
            long nowMs) {
        if (rsn == null || rsn.trim().isEmpty() || slot < 0 || slot > 7 || state == null) {
            return;
        }
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        long safePrice = Math.max(0L, price);
        int safeTotalQty = Math.max(0, totalQty);
        int safeFilledQty = Math.max(0, filledQty);
        long safeSpent = Math.max(0L, spent);

        String fingerprint = buildSlotFingerprint(itemId, state, safePrice, safeTotalQty, safeFilledQty, safeSpent);
        SlotSnapshot[] slots = ensureSlots(key, nowMs);
        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);

        if (state == GrandExchangeOfferState.EMPTY || itemId <= 0) {
            slots[slot] = SlotSnapshot.empty(slot, nowMs);
            if (ledger.lastOfferFingerprints[slot] != null
                    && !fingerprint.equals(ledger.lastOfferFingerprints[slot])) {
                ledger.lastOfferFingerprints[slot] = fingerprint;
                saveLedger(ledger);
            }
            return;
        }

        SlotSnapshot snap = new SlotSnapshot();
        snap.slot = slot;
        snap.itemId = itemId;
        snap.itemName = (itemName != null && !itemName.trim().isEmpty())
                ? itemName.trim()
                : ("Item #" + itemId);
        snap.state = state.name();
        snap.price = safePrice;
        snap.totalQty = safeTotalQty;
        snap.filledQty = safeFilledQty;
        snap.spent = safeSpent;
        snap.openedAtMs = nowMs;
        snap.lastFillAtMs = safeFilledQty > 0 ? nowMs : 0L;
        snap.lastUpdatedMs = nowMs;
        slots[slot] = snap;

        if (!fingerprint.equals(ledger.lastOfferFingerprints[slot])) {
            ledger.lastOfferFingerprints[slot] = fingerprint;
            saveLedger(ledger);
        }
    }

    public synchronized Optional<TradeEvent> onOfferChanged(
            String rsn,
            int slot,
            int itemId,
            String itemName,
            GrandExchangeOfferState state,
            long price,
            int totalQty,
            int filledQty,
            long spent,
            long nowMs) {
        if (rsn == null || rsn.trim().isEmpty() || slot < 0 || slot > 7 || state == null) {
            return Optional.empty();
        }
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        long safePrice = Math.max(0L, price);
        int safeTotalQty = Math.max(0, totalQty);
        int safeFilledQty = Math.max(0, filledQty);
        long safeSpent = Math.max(0L, spent);

        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);
        String fingerprint = buildSlotFingerprint(itemId, state, safePrice, safeTotalQty, safeFilledQty, safeSpent);
        String prevFingerprint = ledger.lastOfferFingerprints[slot];
        if (fingerprint.equals(prevFingerprint)) {
            return Optional.empty();
        }
        ledger.lastOfferFingerprints[slot] = fingerprint;

        SlotSnapshot[] slots = ensureSlots(key, nowMs);
        SlotSnapshot current = slots[slot];

        if (state == GrandExchangeOfferState.EMPTY || itemId <= 0) {
            boolean wasTerminal = current != null && current.isTerminal();
            boolean prevWasTerminal = isTerminalFingerprint(prevFingerprint);
            slots[slot] = SlotSnapshot.empty(slot, nowMs);
            if (wasTerminal || prevWasTerminal) {
                saveLedger(ledger);
            }
            return Optional.empty();
        }

        boolean incomingBuy = isBuyState(state);
        boolean sideChanged = !current.isEmpty()
                && ((incomingBuy && current.isSell()) || (!incomingBuy && current.isBuy()));
        boolean newOffer = current.isEmpty()
                || current.itemId != itemId
                || current.isTerminal()
                || sideChanged
                || safeFilledQty < current.filledQty;

        SlotSnapshot updated = new SlotSnapshot();
        updated.slot = slot;
        updated.itemId = itemId;
        updated.itemName = (itemName != null && !itemName.trim().isEmpty())
                ? itemName.trim()
                : ("Item #" + itemId);
        updated.state = state.name();
        updated.price = safePrice;
        updated.totalQty = safeTotalQty;
        updated.filledQty = safeFilledQty;
        updated.spent = safeSpent;
        updated.openedAtMs = newOffer ? nowMs : current.openedAtMs;
        updated.lastFillAtMs = (!newOffer && safeFilledQty > current.filledQty)
                ? nowMs
                : (newOffer && safeFilledQty > 0 ? nowMs : current.lastFillAtMs);
        updated.lastUpdatedMs = nowMs;
        slots[slot] = updated;

        boolean terminalBuy = (state == GrandExchangeOfferState.BOUGHT
                || state == GrandExchangeOfferState.CANCELLED_BUY) && safeFilledQty > 0;
        boolean terminalSell = (state == GrandExchangeOfferState.SOLD
                || state == GrandExchangeOfferState.CANCELLED_SELL) && safeFilledQty > 0;

        if (!terminalBuy && !terminalSell) {
            return Optional.empty();
        }

        long effectiveSpent = safeSpent > 0L
                ? safeSpent
                : (safePrice > 0L && safeFilledQty > 0 ? safeMultiply(safePrice, (long) safeFilledQty) : 0L);

        // Record canonical dedup key so future Flipping Utilities JSON imports won't duplicate live trades.
        String liveDedupKey = buildOfferDedupKey(
                itemId, state.name(), slot, safePrice, safeFilledQty, effectiveSpent, nowMs);
        ledger.importedOfferKeys.add(liveDedupKey);

        long taxPaid = 0L;

        if (terminalBuy) {
            long derivedUnit = safeSpent > 0L ? safeSpent / safeFilledQty : 0L;
            long unitCost = derivedUnit > 0L ? derivedUnit : safePrice;
            ledger.openLots.add(new OpenLot(
                    itemId, updated.itemName, unitCost, safeFilledQty, safeFilledQty, updated.openedAtMs));
            ledger.limitEntries.add(new LimitEntry(itemId, safeFilledQty, nowMs));
            pruneOldLimits(ledger, nowMs);
            saveLedger(ledger);
        } else {
            long derivedUnit = safeSpent > 0L ? safeSpent / safeFilledQty : 0L;
            long unitSell = derivedUnit > 0L ? derivedUnit : safePrice;
            taxPaid = safeTotalTax(itemId, unitSell, safeFilledQty);
            long taxPerUnit = GeTax.taxPerItem(itemId, unitSell);

            int remainingToMatch = safeFilledQty;
            boolean matchedAny = false;
            for (OpenLot lot : ledger.openLots) {
                if (remainingToMatch <= 0) {
                    break;
                }
                if (lot.itemId != itemId || lot.remainingQty <= 0) {
                    continue;
                }
                int take = Math.min(remainingToMatch, lot.remainingQty);
                long sliceTax = safeMultiply(taxPerUnit, (long) take);
                long grossSell = safeMultiply(unitSell, (long) take);
                long grossBuy = safeMultiply(Math.max(0L, lot.unitPrice), (long) take);
                long sliceProfit = safeSubtract(safeSubtract(grossSell, sliceTax), grossBuy);

                long elapsedSinceOpen = nowMs - lot.openedAtMs;
                boolean isMarginCheck = safeFilledQty == 1
                        && lot.originalQty == 1
                        && elapsedSinceOpen >= 0L
                        && elapsedSinceOpen <= MARGIN_CHECK_MAX_AGE_MS;

                ledger.flips.add(new FlipRecord(
                        UUID.randomUUID().toString(),
                        cleanRsn,
                        itemId,
                        updated.itemName,
                        take,
                        lot.unitPrice,
                        unitSell,
                        sliceTax,
                        sliceProfit,
                        lot.openedAtMs,
                        nowMs,
                        isMarginCheck));
                lot.remainingQty -= take;
                remainingToMatch -= take;
                matchedAny = true;
            }
            if (matchedAny) {
                ledger.openLots.removeIf(lot -> lot.remainingQty <= 0);
                invalidateKpiCache(key);
            }
            // Always persist terminal sell so lastOfferFingerprints & live dedup keys survive restart
            saveLedger(ledger);
        }

        TradeEvent event = TradeEvent.builder()
                .rsn(cleanRsn)
                .slot(slot)
                .itemId(itemId)
                .itemName(updated.itemName)
                .state(state.name())
                .price(safePrice)
                .totalQty(Math.max(safeTotalQty, safeFilledQty))
                .filledQty(safeFilledQty)
                .spent(effectiveSpent)
                .tax(taxPaid)
                .timestamp(nowMs)
                .build();
        return Optional.of(event);
    }

    public synchronized SlotSnapshot[] getSlots(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            SlotSnapshot[] empty = new SlotSnapshot[8];
            long now = System.currentTimeMillis();
            for (int i = 0; i < 8; i++) {
                empty[i] = SlotSnapshot.empty(i, now);
            }
            return empty;
        }
        SlotSnapshot[] src = ensureSlots(rsnKey(rsn), System.currentTimeMillis());
        SlotSnapshot[] copy = new SlotSnapshot[8];
        System.arraycopy(src, 0, copy, 0, 8);
        return copy;
    }

    public synchronized List<FlipRecord> getFlips(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return Collections.emptyList();
        }
        List<FlipRecord> copy = new ArrayList<>(getOrLoadLedger(rsn.trim()).flips);
        copy.sort((a, b) -> Long.compare(b.closedAtMs, a.closedAtMs));
        return copy;
    }

    public synchronized List<OpenLot> getOpenLots(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<>(getOrLoadLedger(rsn.trim()).openLots);
    }

    public synchronized long getLatestOpenBuyCost(String rsn, int itemId) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0) {
            return 0L;
        }
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        for (OpenLot lot : ledger.openLots) {
            if (lot.itemId == itemId && lot.remainingQty > 0) {
                return lot.unitPrice;
            }
        }
        return 0L;
    }

    public synchronized List<Integer> getWatchlist(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return Collections.emptyList();
        }
        return new ArrayList<>(getOrLoadLedger(rsn.trim()).watchlist);
    }

    public synchronized List<String> listKnownRsns() {
        List<String> rsns = new ArrayList<>(ledgers.size());
        for (RsnLedgerState ledger : ledgers.values()) {
            if (ledger != null && ledger.rsn != null && !ledger.rsn.trim().isEmpty()) {
                rsns.add(ledger.rsn.trim());
            }
        }
        rsns.sort(String.CASE_INSENSITIVE_ORDER);
        return rsns;
    }

    public synchronized int getBuyLimitUsed4h(String rsn, int itemId, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0) {
            return 0;
        }
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        long sum = 0L;
        for (LimitEntry entry : ledger.limitEntries) {
            if (entry == null) {
                continue;
            }
            long age = nowMs - entry.timestampMs;
            if (entry.itemId == itemId && age >= 0L && age <= FOUR_HOURS_MS && entry.quantity > 0) {
                sum += entry.quantity;
            }
        }
        return sum > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) sum;
    }

    public synchronized List<FlipRecord> getRecentFlipsForItem(String rsn, int itemId, int maxCount) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0 || maxCount <= 0) {
            return Collections.emptyList();
        }
        List<FlipRecord> out = new ArrayList<>();
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        for (int i = ledger.flips.size() - 1; i >= 0 && out.size() < maxCount; i--) {
            FlipRecord rec = ledger.flips.get(i);
            if (rec.itemId == itemId) {
                out.add(rec);
            }
        }
        return out;
    }

    /**
     * Computes median fill duration (buy-open to sell-close) in milliseconds for an item,
     * falling back to DEFAULT_MEDIAN_FILL_MS when history is sparse (&lt; 2 non-MC flips).
     */
    public synchronized long getMedianFillDurationMs(String rsn, int itemId) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0) {
            return DEFAULT_MEDIAN_FILL_MS;
        }
        List<Long> durations = new ArrayList<>();
        for (FlipRecord rec : getOrLoadLedger(rsn.trim()).flips) {
            if (rec.itemId == itemId
                    && !rec.marginCheck
                    && rec.openedAtMs > 0L
                    && rec.closedAtMs > rec.openedAtMs) {
                durations.add(Math.max(60_000L, rec.closedAtMs - rec.openedAtMs));
            }
        }
        if (durations.size() < 2) {
            return DEFAULT_MEDIAN_FILL_MS;
        }
        Collections.sort(durations);
        int mid = durations.size() / 2;
        if (durations.size() % 2 == 0) {
            return (durations.get(mid - 1) + durations.get(mid)) / 2L;
        }
        return durations.get(mid);
    }

    /**
     * Flags an active (non-empty, non-terminal) GE slot as stale once elapsed open time
     * exceeds 1.5x the item's median fill duration so undercut offers get repriced immediately.
     */
    public synchronized boolean isSlotStale(String rsn, SlotSnapshot slot, long nowMs) {
        if (slot == null || slot.isEmpty() || slot.isTerminal() || slot.openedAtMs <= 0L) {
            return false;
        }
        long elapsedMs = Math.max(0L, nowMs - slot.openedAtMs);
        long medianMs = getMedianFillDurationMs(rsn, slot.itemId);
        long thresholdMs = Math.round(medianMs * STALE_FILL_MULTIPLIER);
        return elapsedMs > thresholdMs;
    }

    public synchronized long getSessionPnl(String rsn, long sinceMs) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0L;
        }
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        KpiCache cache = getOrCreateKpiCache(key);
        if (cache.sessionValid && cache.sessionSinceMs == sinceMs) {
            return cache.sessionPnl;
        }
        long sum = 0L;
        for (FlipRecord rec : getOrLoadLedger(cleanRsn).flips) {
            if (rec.closedAtMs >= sinceMs) {
                sum = safeAdd(sum, rec.netProfit);
            }
        }
        cache.sessionSinceMs = sinceMs;
        cache.sessionPnl = sum;
        cache.sessionValid = true;
        return sum;
    }

    public synchronized long getDailyPnl(String rsn, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0L;
        }
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        KpiCache cache = getOrCreateKpiCache(key);
        if (cache.dailyValid && nowMs >= cache.dailyCachedAtMs && nowMs <= cache.dailyValidUntilMs) {
            return cache.dailyPnl;
        }
        long sinceMs = nowMs - ONE_DAY_MS;
        long sum = 0L;
        long earliestExpiry = Long.MAX_VALUE;
        for (FlipRecord rec : getOrLoadLedger(cleanRsn).flips) {
            if (rec.closedAtMs >= sinceMs) {
                sum = safeAdd(sum, rec.netProfit);
                long expiry = safeAdd(rec.closedAtMs, ONE_DAY_MS);
                if (expiry < earliestExpiry) {
                    earliestExpiry = expiry;
                }
            }
        }
        cache.dailyCachedAtMs = nowMs;
        cache.dailyValidUntilMs = earliestExpiry;
        cache.dailyPnl = sum;
        cache.dailyValid = true;
        return sum;
    }

    public synchronized long getWeeklyPnl(String rsn, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0L;
        }
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        KpiCache cache = getOrCreateKpiCache(key);
        if (cache.weeklyValid && nowMs >= cache.weeklyCachedAtMs && nowMs <= cache.weeklyValidUntilMs) {
            return cache.weeklyPnl;
        }
        long sinceMs = nowMs - ONE_WEEK_MS;
        long sum = 0L;
        long earliestExpiry = Long.MAX_VALUE;
        for (FlipRecord rec : getOrLoadLedger(cleanRsn).flips) {
            if (rec.closedAtMs >= sinceMs) {
                sum = safeAdd(sum, rec.netProfit);
                long expiry = safeAdd(rec.closedAtMs, ONE_WEEK_MS);
                if (expiry < earliestExpiry) {
                    earliestExpiry = expiry;
                }
            }
        }
        cache.weeklyCachedAtMs = nowMs;
        cache.weeklyValidUntilMs = earliestExpiry;
        cache.weeklyPnl = sum;
        cache.weeklyValid = true;
        return sum;
    }

    public synchronized int getWinsExclMc(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        return ensureCountStats(rsn.trim()).winsExclMc;
    }

    public synchronized int getTotalFlipsExclMc(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        return ensureCountStats(rsn.trim()).totalFlipsExclMc;
    }

    public synchronized double getWinRatePctExclMc(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0.0;
        }
        KpiCache stats = ensureCountStats(rsn.trim());
        if (stats.totalFlipsExclMc == 0) {
            return 0.0;
        }
        return ((double) stats.winsExclMc / (double) stats.totalFlipsExclMc) * 100.0;
    }

    public synchronized long getActiveGpPerHour(String rsn, long sessionStartMs, long activeElapsedMs) {
        if (rsn == null || rsn.trim().isEmpty() || activeElapsedMs < 60_000L) {
            return 0L;
        }
        long pnl = getSessionPnl(rsn, sessionStartMs);
        double hours = (double) activeElapsedMs / 3_600_000.0;
        if (hours <= 0.0 || Double.isNaN(hours) || Double.isInfinite(hours)) {
            return 0L;
        }
        double rate = (double) pnl / hours;
        if (Double.isNaN(rate) || Double.isInfinite(rate)) {
            return 0L;
        }
        return Math.round(rate);
    }

    public synchronized boolean toggleMarginCheck(String rsn, String flipId) {
        if (rsn == null || rsn.trim().isEmpty() || flipId == null || flipId.isEmpty()) {
            return false;
        }
        String cleanRsn = rsn.trim();
        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);
        for (int i = 0; i < ledger.flips.size(); i++) {
            FlipRecord rec = ledger.flips.get(i);
            if (flipId.equals(rec.id)) {
                // Replace with a new record instance so background serializer never observes in-place mutation
                ledger.flips.set(i, new FlipRecord(
                        rec.id,
                        rec.rsn,
                        rec.itemId,
                        rec.itemName,
                        rec.quantity,
                        rec.buyUnitPrice,
                        rec.sellUnitPrice,
                        rec.taxPaid,
                        rec.netProfit,
                        rec.openedAtMs,
                        rec.closedAtMs,
                        !rec.marginCheck));
                invalidateKpiCache(rsnKey(cleanRsn));
                saveLedger(ledger);
                return true;
            }
        }
        return false;
    }

    public synchronized boolean toggleWatchlist(String rsn, int itemId) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0) {
            return false;
        }
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        int idx = ledger.watchlist.indexOf(itemId);
        boolean added;
        if (idx >= 0) {
            ledger.watchlist.remove(idx);
            added = false;
        } else {
            ledger.watchlist.add(itemId);
            added = true;
        }
        saveLedger(ledger);
        return added;
    }

    /**
     * Prunes completed flips, stale abandoned open lots, and old dedup keys for the given RSN
     * by retention age (days) and/or maximum count, persisting atomically if anything changed.
     * Values &lt;= 0 mean unlimited for flips/lots (importedOfferKeys still obeys a safety cap).
     *
     * @return number of completed flips pruned
     */
    public synchronized int applyRetention(String rsn, int retentionDays, int maxFlips, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        String cleanRsn = rsn.trim();
        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);
        int flipsBefore = ledger.flips.size();
        int lotsBefore = ledger.openLots.size();
        int keysBefore = ledger.importedOfferKeys.size();
        int limitsBefore = ledger.limitEntries.size();

        pruneOldLimits(ledger, nowMs);

        if (retentionDays > 0) {
            long cutoffMs = nowMs - safeMultiply((long) retentionDays, ONE_DAY_MS);
            ledger.flips.removeIf(f -> f == null || f.closedAtMs < cutoffMs);
            ledger.openLots.removeIf(lot -> lot == null || (lot.openedAtMs > 0L && lot.openedAtMs < cutoffMs));
            ledger.importedOfferKeys.removeIf(k -> {
                long ts = extractTimestampFromDedupKey(k);
                return ts > 0L && ts < cutoffMs;
            });
        }

        if (maxFlips > 0 && ledger.flips.size() > maxFlips) {
            ledger.flips.sort(Comparator.comparingLong(f -> f.closedAtMs));
            int toDrop = ledger.flips.size() - maxFlips;
            ledger.flips.subList(0, toDrop).clear();
        }

        int keyCap = maxFlips > 0
                ? Math.max(maxFlips * 4, 1_000)
                : MAX_IMPORTED_KEYS_DEFAULT;
        if (ledger.importedOfferKeys.size() > keyCap) {
            int dropKeys = ledger.importedOfferKeys.size() - keyCap;
            ledger.importedOfferKeys.subList(0, dropKeys).clear();
        }

        int flipsRemoved = flipsBefore - ledger.flips.size();
        boolean changed = flipsRemoved > 0
                || ledger.openLots.size() != lotsBefore
                || ledger.importedOfferKeys.size() != keysBefore
                || ledger.limitEntries.size() != limitsBefore;

        if (flipsRemoved > 0) {
            invalidateKpiCache(rsnKey(cleanRsn));
        }
        if (changed) {
            saveLedger(ledger);
        }
        return flipsRemoved;
    }

    /**
     * Parses a Flipping Utilities account JSON export, extracts completed buy/sell offers,
     * and ingests them chronologically with FIFO matching and deduplication.
     *
     * @return count of newly imported completed trades
     */
    public synchronized int importFlippingUtilitiesJson(String rsn, String jsonContent) {
        if (rsn == null || rsn.trim().isEmpty() || jsonContent == null || jsonContent.trim().isEmpty()) {
            return 0;
        }
        String cleanRsn = rsn.trim();
        JsonElement root;
        try {
            root = new JsonParser().parse(jsonContent);
        } catch (RuntimeException ex) {
            log.warn("Invalid Flipping Utilities JSON for {}: {}", cleanRsn, ex.getMessage());
            return 0;
        }
        if (root == null || root.isJsonNull()) {
            return 0;
        }

        List<ImportedOffer> extracted = new ArrayList<>();
        extractOffersFromRoot(root, extracted);
        if (extracted.isEmpty()) {
            return 0;
        }

        // Chronological order; on equal timestamp process buys before sells for FIFO matching
        extracted.sort((a, b) -> {
            int cmp = Long.compare(a.timeMs, b.timeMs);
            if (cmp != 0) {
                return cmp;
            }
            return Boolean.compare(!a.isBuy, !b.isBuy);
        });

        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);
        Set<String> seenKeys = new HashSet<>(ledger.importedOfferKeys);
        List<ParsedDedupKey> existingKeys = parseExistingDedupKeys(ledger.importedOfferKeys);
        int imported = 0;
        boolean flipsAdded = false;

        for (ImportedOffer offer : extracted) {
            String key = offer.dedupKey();
            if (seenKeys.contains(key) || matchesExistingLiveTrade(offer, existingKeys)) {
                continue;
            }
            seenKeys.add(key);
            ledger.importedOfferKeys.add(key);

            if (offer.isBuy) {
                long unitCost = offer.spent > 0L ? (offer.spent / offer.quantity) : offer.price;
                if (unitCost <= 0L) {
                    unitCost = offer.price;
                }
                ledger.openLots.add(new OpenLot(
                        offer.itemId, offer.itemName, unitCost, offer.quantity, offer.quantity, offer.timeMs));
                ledger.openLots.sort(Comparator.comparingLong(lot -> lot.openedAtMs));
            } else {
                long unitSell = offer.spent > 0L ? (offer.spent / offer.quantity) : offer.price;
                if (unitSell <= 0L) {
                    unitSell = offer.price;
                }
                long taxPerUnit = GeTax.taxPerItem(offer.itemId, unitSell);
                int remainingToMatch = offer.quantity;
                for (OpenLot lot : ledger.openLots) {
                    if (remainingToMatch <= 0) {
                        break;
                    }
                    if (lot.itemId != offer.itemId || lot.remainingQty <= 0) {
                        continue;
                    }
                    // Never pair historical imported sells against newer pre-existing live open lots
                    if (lot.openedAtMs > offer.timeMs) {
                        continue;
                    }
                    int take = Math.min(remainingToMatch, lot.remainingQty);
                    long sliceTax = safeMultiply(taxPerUnit, (long) take);
                    long grossSell = safeMultiply(unitSell, (long) take);
                    long grossBuy = safeMultiply(Math.max(0L, lot.unitPrice), (long) take);
                    long sliceProfit = safeSubtract(safeSubtract(grossSell, sliceTax), grossBuy);

                    long elapsedSinceOpen = offer.timeMs - lot.openedAtMs;
                    boolean isMarginCheck = offer.quantity == 1
                            && lot.originalQty == 1
                            && elapsedSinceOpen >= 0L
                            && elapsedSinceOpen <= MARGIN_CHECK_MAX_AGE_MS;

                    ledger.flips.add(new FlipRecord(
                            UUID.randomUUID().toString(),
                            cleanRsn,
                            offer.itemId,
                            offer.itemName,
                            take,
                            lot.unitPrice,
                            unitSell,
                            sliceTax,
                            sliceProfit,
                            lot.openedAtMs,
                            offer.timeMs,
                            isMarginCheck));
                    lot.remainingQty -= take;
                    remainingToMatch -= take;
                    flipsAdded = true;
                }
                ledger.openLots.removeIf(lot -> lot.remainingQty <= 0);
            }
            imported++;
        }

        if (flipsAdded) {
            invalidateKpiCache(rsnKey(cleanRsn));
        }
        if (imported > 0) {
            saveLedger(ledger);
        }
        return imported;
    }

    private static void extractOffersFromRoot(JsonElement root, List<ImportedOffer> out) {
        if (root.isJsonArray()) {
            collectOfferArray(root.getAsJsonArray(), 0, null, out);
            return;
        }
        if (!root.isJsonObject()) {
            return;
        }
        JsonObject obj = root.getAsJsonObject();
        if (obj.has("tradesForAccount") && obj.get("tradesForAccount").isJsonArray()) {
            for (JsonElement itemEl : obj.getAsJsonArray("tradesForAccount")) {
                if (!itemEl.isJsonObject()) {
                    continue;
                }
                JsonObject itemObj = itemEl.getAsJsonObject();
                int fallbackItemId = readInt(itemObj, "itemId", readInt(itemObj, "id", 0));
                String fallbackName = readString(itemObj, "itemName", readString(itemObj, "name", null));
                boolean extractedFromHistory = false;
                if (itemObj.has("history") && itemObj.get("history").isJsonObject()) {
                    JsonObject hist = itemObj.getAsJsonObject("history");
                    if (hist.has("standardisedOffers") && hist.get("standardisedOffers").isJsonArray()) {
                        collectOfferArray(hist.getAsJsonArray("standardisedOffers"), fallbackItemId, fallbackName, out);
                        extractedFromHistory = true;
                    } else if (hist.has("compressedOfferList") && hist.get("compressedOfferList").isJsonArray()) {
                        collectOfferArray(hist.getAsJsonArray("compressedOfferList"), fallbackItemId, fallbackName, out);
                        extractedFromHistory = true;
                    }
                }
                if (!extractedFromHistory && itemObj.has("offers") && itemObj.get("offers").isJsonArray()) {
                    collectOfferArray(itemObj.getAsJsonArray("offers"), fallbackItemId, fallbackName, out);
                }
            }
        } else if (obj.has("offers") && obj.get("offers").isJsonArray()) {
            collectOfferArray(obj.getAsJsonArray("offers"), 0, null, out);
        }
    }

    private static void collectOfferArray(
            JsonArray arr, int fallbackItemId, String fallbackName, List<ImportedOffer> out) {
        for (JsonElement el : arr) {
            if (!el.isJsonObject()) {
                continue;
            }
            ImportedOffer parsed = parseImportedOffer(el.getAsJsonObject(), fallbackItemId, fallbackName);
            if (parsed != null) {
                out.add(parsed);
            }
        }
    }

    private static ImportedOffer parseImportedOffer(JsonObject o, int fallbackItemId, String fallbackName) {
        int itemId = readInt(o, "id", readInt(o, "itemId", fallbackItemId));
        if (itemId <= 0) {
            return null;
        }

        // In Flipping Utilities compressed JSON, "st" is state, "b" is buy boolean, and "s" is slot (int).
        // Never read "s" as state!
        String stateRaw = readString(o, "state", readString(o, "st", "")).trim().toUpperCase(Locale.ROOT);
        int slot = readInt(o, "slot", readInt(o, "s", -1));

        int qty = readInt(o, "currentQuantityInTrade",
                readInt(o, "cQIT",
                        readInt(o, "filledQty",
                                readInt(o, "quantity",
                                        readInt(o, "totalQuantityInTrade",
                                                readInt(o, "tQIT", 0))))));
        if (qty <= 0) {
            return null;
        }

        boolean isBuy;
        if ("BOUGHT".equals(stateRaw) || "CANCELLED_BUY".equals(stateRaw)) {
            isBuy = true;
        } else if ("SOLD".equals(stateRaw) || "CANCELLED_SELL".equals(stateRaw)) {
            isBuy = false;
        } else if (stateRaw.isEmpty()) {
            Boolean buyFlag = readOptionalBoolean(o, "buy");
            if (buyFlag == null) {
                buyFlag = readOptionalBoolean(o, "b");
            }
            if (buyFlag == null) {
                return null;
            }
            int totalQty = readInt(o, "totalQuantityInTrade", readInt(o, "tQIT", qty));
            if (totalQty > 0 && qty < totalQty) {
                // Incomplete trade with no terminal state -> skip
                return null;
            }
            isBuy = buyFlag;
            stateRaw = isBuy ? "BOUGHT" : "SOLD";
        } else {
            // Skip in-progress or empty offers (BUYING, SELLING, EMPTY, unknown)
            return null;
        }

        long price = readLong(o, "price", readLong(o, "p", 0L));
        long spent = readLong(o, "spent", readLong(o, "tS", readLong(o, "totalSpent", 0L)));
        if (price <= 0L && spent <= 0L) {
            return null;
        }
        if (price <= 0L) {
            price = spent / qty;
        }
        long effectiveSpent = spent > 0L ? spent : safeMultiply(price, (long) qty);

        long timeMs = readTimestampMs(o);
        if (timeMs <= 0L) {
            // Skip offers without a valid deterministic timestamp to preserve dedup idempotency
            return null;
        }

        String name = readString(o, "itemName", readString(o, "name", fallbackName));
        if (name == null || name.trim().isEmpty()) {
            name = "Item #" + itemId;
        } else {
            name = name.trim();
        }
        return new ImportedOffer(itemId, name, isBuy, stateRaw, slot, price, qty, Math.max(0L, effectiveSpent), timeMs);
    }

    private static long readTimestampMs(JsonObject o) {
        for (String key : new String[]{"time", "t", "timestamp"}) {
            if (!o.has(key) || o.get(key).isJsonNull()) {
                continue;
            }
            JsonElement el = o.get(key);
            if (el.isJsonPrimitive()) {
                if (el.getAsJsonPrimitive().isNumber()) {
                    long val = el.getAsLong();
                    if (val <= 0L) {
                        continue;
                    }
                    if (val < 10_000_000_000L) {
                        return val * 1_000L;
                    }
                    return val;
                }
                if (el.getAsJsonPrimitive().isString()) {
                    String s = el.getAsString().trim();
                    try {
                        long val = Long.parseLong(s);
                        if (val <= 0L) {
                            continue;
                        }
                        return val < 10_000_000_000L ? val * 1_000L : val;
                    } catch (NumberFormatException ignored) {
                        try {
                            long epochMs = Instant.parse(s).toEpochMilli();
                            if (epochMs > 0L) {
                                return epochMs;
                            }
                        } catch (RuntimeException ignoredIso) {
                            // Ignore unparseable timestamp string
                        }
                    }
                }
            }
        }
        return -1L;
    }

    private static int readInt(JsonObject o, String key, int fallback) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return o.get(key).getAsInt();
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static long readLong(JsonObject o, String key, long fallback) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return o.get(key).getAsLong();
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static String readString(JsonObject o, String key, String fallback) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return fallback;
        }
        try {
            return o.get(key).getAsString();
        } catch (RuntimeException ex) {
            return fallback;
        }
    }

    private static Boolean readOptionalBoolean(JsonObject o, String key) {
        if (!o.has(key) || o.get(key).isJsonNull()) {
            return null;
        }
        JsonElement el = o.get(key);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) {
            return null;
        }
        return el.getAsBoolean();
    }

    static String buildOfferDedupKey(
            int itemId, String state, int slot, long price, int quantity, long spent, long timeMs) {
        return itemId + "|" + state + "|" + slot + "|" + price + "|" + quantity + "|" + spent + "|" + timeMs;
    }

    private static long extractTimestampFromDedupKey(String key) {
        if (key == null || key.isEmpty()) {
            return -1L;
        }
        int lastSep = key.lastIndexOf('|');
        if (lastSep < 0 || lastSep + 1 >= key.length()) {
            return -1L;
        }
        try {
            return Long.parseLong(key.substring(lastSep + 1));
        } catch (NumberFormatException ex) {
            return -1L;
        }
    }

    private static final class ParsedDedupKey {
        final int itemId;
        final String state;
        final int slot;
        final long price;
        final int quantity;
        final long spent;
        final long timeMs;

        ParsedDedupKey(int itemId, String state, int slot, long price, int quantity, long spent, long timeMs) {
            this.itemId = itemId;
            this.state = state;
            this.slot = slot;
            this.price = price;
            this.quantity = quantity;
            this.spent = spent;
            this.timeMs = timeMs;
        }
    }

    private static List<ParsedDedupKey> parseExistingDedupKeys(List<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return Collections.emptyList();
        }
        List<ParsedDedupKey> out = new ArrayList<>(keys.size());
        for (String key : keys) {
            if (key == null) {
                continue;
            }
            String[] parts = key.split("\\|");
            try {
                if (parts.length == 7) {
                    out.add(new ParsedDedupKey(
                            Integer.parseInt(parts[0]),
                            parts[1],
                            Integer.parseInt(parts[2]),
                            Long.parseLong(parts[3]),
                            Integer.parseInt(parts[4]),
                            Long.parseLong(parts[5]),
                            Long.parseLong(parts[6])));
                } else if (parts.length == 5) {
                    // Legacy 5-part key: itemId|state|price|qty|timeMs
                    out.add(new ParsedDedupKey(
                            Integer.parseInt(parts[0]),
                            parts[1],
                            -1,
                            Long.parseLong(parts[2]),
                            Integer.parseInt(parts[3]),
                            0L,
                            Long.parseLong(parts[4])));
                }
            } catch (NumberFormatException ignored) {
                // Skip malformed historical key
            }
        }
        return out;
    }

    private static boolean matchesExistingLiveTrade(ImportedOffer offer, List<ParsedDedupKey> existingKeys) {
        for (ParsedDedupKey existing : existingKeys) {
            if (existing.itemId != offer.itemId
                    || existing.quantity != offer.quantity
                    || existing.price != offer.price
                    || !existing.state.equals(offer.state)) {
                continue;
            }
            if (existing.slot >= 0 && offer.slot >= 0 && existing.slot != offer.slot) {
                continue;
            }
            if (existing.spent > 0L && offer.spent > 0L && existing.spent != offer.spent) {
                continue;
            }
            if (Math.abs(existing.timeMs - offer.timeMs) <= LIVE_IMPORT_FUZZY_WINDOW_MS) {
                return true;
            }
        }
        return false;
    }

    private static final class ImportedOffer {
        final int itemId;
        final String itemName;
        final boolean isBuy;
        final String state;
        final int slot;
        final long price;
        final int quantity;
        final long spent;
        final long timeMs;

        ImportedOffer(
                int itemId,
                String itemName,
                boolean isBuy,
                String state,
                int slot,
                long price,
                int quantity,
                long spent,
                long timeMs) {
            this.itemId = itemId;
            this.itemName = itemName;
            this.isBuy = isBuy;
            this.state = state;
            this.slot = slot;
            this.price = price;
            this.quantity = quantity;
            this.spent = spent;
            this.timeMs = timeMs;
        }

        String dedupKey() {
            return buildOfferDedupKey(itemId, state, slot, price, quantity, spent, timeMs);
        }
    }

    /**
     * Produces a safe, cross-platform filename stem (without extension) for any RSN string,
     * stripping path separators, handling Windows reserved device names, and bounding length.
     */
    public static String sanitizeRsnFilename(String rsn) {
        String trimmed = rsn == null ? "" : rsn.trim();
        String safe = trimmed.replaceAll("[^A-Za-z0-9_-]", "_");
        if (safe.length() > MAX_RSN_FILENAME_LEN) {
            safe = safe.substring(0, MAX_RSN_FILENAME_LEN);
        }
        if (safe.isEmpty() || safe.replace("_", "").isEmpty()) {
            String hex = Integer.toHexString(trimmed.toLowerCase(Locale.ROOT).hashCode());
            return "rsn_" + hex;
        }
        if (WINDOWS_RESERVED_NAME.matcher(safe).matches()) {
            return "rsn_" + safe;
        }
        return safe;
    }

    private static String rsnKey(String rsn) {
        return rsn.trim().toLowerCase(Locale.ROOT);
    }

    private static String buildSlotFingerprint(
            int itemId,
            GrandExchangeOfferState state,
            long price,
            int totalQty,
            int filledQty,
            long spent) {
        return itemId + "|" + state.name() + "|" + price + "|" + totalQty + "|" + filledQty + "|" + spent;
    }

    private static boolean isTerminalFingerprint(String fp) {
        if (fp == null) {
            return false;
        }
        return fp.contains("|BOUGHT|")
                || fp.contains("|SOLD|")
                || fp.contains("|CANCELLED_BUY|")
                || fp.contains("|CANCELLED_SELL|");
    }

    private KpiCache getOrCreateKpiCache(String key) {
        return kpiCaches.computeIfAbsent(key, k -> new KpiCache());
    }

    private void invalidateKpiCache(String key) {
        kpiCaches.remove(key);
    }

    private KpiCache ensureCountStats(String cleanRsn) {
        String key = rsnKey(cleanRsn);
        KpiCache cache = getOrCreateKpiCache(key);
        if (cache.countsValid) {
            return cache;
        }
        int wins = 0;
        int total = 0;
        for (FlipRecord rec : getOrLoadLedger(cleanRsn).flips) {
            if (!rec.marginCheck) {
                total++;
                if (rec.netProfit > 0L) {
                    wins++;
                }
            }
        }
        cache.winsExclMc = wins;
        cache.totalFlipsExclMc = total;
        cache.countsValid = true;
        return cache;
    }

    private SlotSnapshot[] ensureSlots(String normalizedKey, long nowMs) {
        return liveSlots.computeIfAbsent(normalizedKey, k -> {
            SlotSnapshot[] arr = new SlotSnapshot[8];
            for (int i = 0; i < 8; i++) {
                arr[i] = SlotSnapshot.empty(i, nowMs);
            }
            return arr;
        });
    }

    private RsnLedgerState getOrLoadLedger(String rsn) {
        String cleanRsn = rsn.trim();
        String key = rsnKey(cleanRsn);
        RsnLedgerState existing = ledgers.get(key);
        if (existing != null) {
            return existing;
        }
        File file = ledgerFile(cleanRsn);
        if (file.isFile()) {
            RsnLedgerState parsed = readLedgerSafely(file, cleanRsn);
            if (parsed != null) {
                ledgers.put(key, parsed);
                return parsed;
            }
        }
        RsnLedgerState fresh = new RsnLedgerState(cleanRsn);
        ledgers.put(key, fresh);
        return fresh;
    }

    private void loadAllExisting() {
        if (storageDir == null || !storageDir.isDirectory()) {
            return;
        }
        File[] files = storageDir.listFiles((dir, name) -> name.endsWith(".json"));
        if (files == null) {
            return;
        }
        for (File file : files) {
            RsnLedgerState parsed = readLedgerSafely(file, null);
            if (parsed != null && parsed.rsn != null && !parsed.rsn.trim().isEmpty()) {
                String clean = parsed.rsn.trim();
                parsed.rsn = clean;
                ledgers.put(rsnKey(clean), parsed);
            }
        }
    }

    private RsnLedgerState readLedgerSafely(File file, String fallbackRsn) {
        try {
            String json = Files.readString(file.toPath(), StandardCharsets.UTF_8);
            if (json == null || json.trim().isEmpty()) {
                backupCorruptFile(file);
                return null;
            }
            RsnLedgerState parsed = gson.fromJson(json, RsnLedgerState.class);
            if (parsed == null) {
                backupCorruptFile(file);
                return null;
            }
            if ((parsed.rsn == null || parsed.rsn.trim().isEmpty()) && fallbackRsn != null) {
                parsed.rsn = fallbackRsn;
            }
            normalizeLedger(parsed);
            return parsed;
        } catch (IOException | RuntimeException ex) {
            log.warn("Recovering from corrupt/unreadable ledger file {}: {}", file.getName(), ex.getMessage());
            backupCorruptFile(file);
            return null;
        }
    }

    private static void normalizeLedger(RsnLedgerState ledger) {
        if (ledger.openLots == null) {
            ledger.openLots = new ArrayList<>();
        } else {
            ledger.openLots.removeIf(lot -> lot == null || lot.itemId <= 0 || lot.remainingQty <= 0);
            for (OpenLot lot : ledger.openLots) {
                if (lot.itemName == null || lot.itemName.isEmpty()) {
                    lot.itemName = "Item #" + lot.itemId;
                }
                if (lot.originalQty <= 0) {
                    lot.originalQty = lot.remainingQty;
                }
            }
        }
        if (ledger.flips == null) {
            ledger.flips = new ArrayList<>();
        } else {
            ledger.flips.removeIf(f -> f == null || f.itemId <= 0 || f.quantity <= 0);
            for (FlipRecord f : ledger.flips) {
                if (f.id == null || f.id.isEmpty()) {
                    f.id = UUID.randomUUID().toString();
                }
                if (f.itemName == null || f.itemName.isEmpty()) {
                    f.itemName = "Item #" + f.itemId;
                }
            }
        }
        if (ledger.watchlist == null) {
            ledger.watchlist = new ArrayList<>();
        } else {
            ledger.watchlist.removeIf(id -> id == null || id <= 0);
        }
        if (ledger.limitEntries == null) {
            ledger.limitEntries = new ArrayList<>();
        } else {
            ledger.limitEntries.removeIf(e -> e == null || e.itemId <= 0 || e.quantity <= 0);
        }
        if (ledger.importedOfferKeys == null) {
            ledger.importedOfferKeys = new ArrayList<>();
        } else {
            ledger.importedOfferKeys.removeIf(k -> k == null || k.isEmpty());
        }
        if (ledger.lastOfferFingerprints == null || ledger.lastOfferFingerprints.length != 8) {
            String[] resized = new String[8];
            if (ledger.lastOfferFingerprints != null) {
                System.arraycopy(
                        ledger.lastOfferFingerprints,
                        0,
                        resized,
                        0,
                        Math.min(8, ledger.lastOfferFingerprints.length));
            }
            ledger.lastOfferFingerprints = resized;
        }
    }

    private void backupCorruptFile(File corruptFile) {
        if (corruptFile == null || !corruptFile.isFile()) {
            return;
        }
        File backup = new File(
                corruptFile.getParentFile(),
                corruptFile.getName() + ".corrupt." + System.currentTimeMillis());
        try {
            Files.move(corruptFile.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING);
            log.warn("Moved corrupt ledger {} to {}", corruptFile.getName(), backup.getName());
        } catch (IOException ex) {
            log.warn("Unable to move corrupt ledger {}: {}", corruptFile.getName(), ex.getMessage());
        }
    }

    private void saveLedger(RsnLedgerState ledger) {
        if (storageDir == null || ledger == null || ledger.rsn == null || ledger.rsn.trim().isEmpty()) {
            return;
        }
        RsnLedgerState snapshot = snapshotLedger(ledger);
        if (!asyncPersistence || closed || saveExecutor == null || saveExecutor.isShutdown()) {
            writeLedgerAtomically(snapshot);
            return;
        }
        String key = rsnKey(snapshot.rsn);
        pendingSaves.put(key, snapshot);
        if (scheduledSaveKeys.add(key)) {
            submitDrain(key);
        }
    }

    private void submitDrain(String key) {
        try {
            saveExecutor.execute(() -> drainSave(key));
        } catch (RejectedExecutionException ex) {
            scheduledSaveKeys.remove(key);
            RsnLedgerState snap = pendingSaves.remove(key);
            if (snap != null) {
                writeLedgerAtomically(snap);
            }
        }
    }

    private void drainSave(String key) {
        try {
            RsnLedgerState snapshot;
            while ((snapshot = pendingSaves.remove(key)) != null) {
                writeLedgerAtomically(snapshot);
            }
        } finally {
            scheduledSaveKeys.remove(key);
            if (pendingSaves.containsKey(key) && scheduledSaveKeys.add(key)) {
                submitDrain(key);
            }
        }
    }

    private static RsnLedgerState snapshotLedger(RsnLedgerState src) {
        RsnLedgerState copy = new RsnLedgerState(src.rsn);
        copy.openLots = new ArrayList<>(src.openLots.size());
        for (OpenLot lot : src.openLots) {
            copy.openLots.add(new OpenLot(
                    lot.itemId, lot.itemName, lot.unitPrice, lot.originalQty, lot.remainingQty, lot.openedAtMs));
        }
        copy.flips = new ArrayList<>(src.flips);
        copy.watchlist = new ArrayList<>(src.watchlist);
        copy.limitEntries = new ArrayList<>(src.limitEntries);
        copy.importedOfferKeys = new ArrayList<>(src.importedOfferKeys);
        copy.lastOfferFingerprints = Arrays.copyOf(src.lastOfferFingerprints, 8);
        return copy;
    }

    private void writeLedgerAtomically(RsnLedgerState ledger) {
        if (storageDir == null) {
            return;
        }
        if (!storageDir.exists() && !storageDir.mkdirs()) {
            log.warn("Unable to create storage dir {}", storageDir.getAbsolutePath());
            return;
        }
        File target = ledgerFile(ledger.rsn);
        Path targetPath = target.toPath();
        Path tmpPath = new File(storageDir, target.getName() + ".tmp").toPath();
        try {
            Files.writeString(tmpPath, gson.toJson(ledger), StandardCharsets.UTF_8);
            try {
                Files.move(
                        tmpPath,
                        targetPath,
                        StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException | AccessDeniedException atomicEx) {
                Files.move(tmpPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException ex) {
            log.warn("Failed writing ledger for {}: {}", ledger.rsn, ex.getMessage());
            try {
                Files.deleteIfExists(tmpPath);
            } catch (IOException ignored) {
                // Best-effort cleanup
            }
        }
    }

    private void pruneOldLimits(RsnLedgerState ledger, long nowMs) {
        ledger.limitEntries.removeIf(e -> e == null || (nowMs - e.timestampMs) > FOUR_HOURS_MS);
    }

    private File ledgerFile(String rsn) {
        String safe = sanitizeRsnFilename(rsn);
        Path base = storageDir.toPath().toAbsolutePath().normalize();
        Path resolved = base.resolve(safe + ".json").normalize();
        if (!resolved.startsWith(base)) {
            resolved = base.resolve("rsn_" + Integer.toHexString(safe.hashCode()) + ".json");
        }
        return resolved.toFile();
    }

    private static boolean isBuyState(GrandExchangeOfferState state) {
        return state == GrandExchangeOfferState.BUYING
                || state == GrandExchangeOfferState.BOUGHT
                || state == GrandExchangeOfferState.CANCELLED_BUY;
    }

    private static long safeTotalTax(int itemId, long unitSell, long qty) {
        try {
            return GeTax.totalTax(itemId, unitSell, qty);
        } catch (ArithmeticException overflow) {
            return Long.MAX_VALUE;
        }
    }

    private static long safeMultiply(long a, long b) {
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException overflow) {
            return (a < 0L) ^ (b < 0L) ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
    }

    private static long safeAdd(long a, long b) {
        try {
            return Math.addExact(a, b);
        } catch (ArithmeticException overflow) {
            return b > 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
        }
    }

    private static long safeSubtract(long a, long b) {
        try {
            return Math.subtractExact(a, b);
        } catch (ArithmeticException overflow) {
            return b > 0L ? Long.MIN_VALUE : Long.MAX_VALUE;
        }
    }
}
