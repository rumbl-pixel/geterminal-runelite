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

    private static final Pattern WINDOWS_RESERVED_NAME =
            Pattern.compile("^(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])$");
    private static final int MAX_RSN_FILENAME_LEN = 64;

    private final File storageDir;
    private final Gson gson;
    private final Map<String, RsnLedgerState> ledgers = new HashMap<>();
    private final Map<String, SlotSnapshot[]> liveSlots = new HashMap<>();
    private final Map<String, String[]> lastOfferFingerprints = new HashMap<>();

    public FlipLogEngine(File storageDir, Gson gson) {
        this.storageDir = storageDir;
        this.gson = gson;
        loadAllExisting();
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
        long safePrice = Math.max(0L, price);
        int safeTotalQty = Math.max(0, totalQty);
        int safeFilledQty = Math.max(0, filledQty);
        long safeSpent = Math.max(0L, spent);

        String fingerprint = itemId + "|" + state.name() + "|" + safePrice + "|" + safeTotalQty + "|"
                + safeFilledQty + "|" + safeSpent;
        String[] fps = lastOfferFingerprints.computeIfAbsent(cleanRsn, k -> new String[8]);
        if (fingerprint.equals(fps[slot])) {
            return Optional.empty();
        }
        fps[slot] = fingerprint;

        SlotSnapshot[] slots = ensureSlots(cleanRsn, nowMs);
        SlotSnapshot current = slots[slot];

        if (state == GrandExchangeOfferState.EMPTY || itemId <= 0) {
            slots[slot] = SlotSnapshot.empty(slot, nowMs);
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

        RsnLedgerState ledger = getOrLoadLedger(cleanRsn);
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
                saveLedger(ledger);
            }
        }

        long effectiveSpent = safeSpent > 0L
                ? safeSpent
                : (safePrice > 0L && safeFilledQty > 0 ? safeMultiply(safePrice, (long) safeFilledQty) : 0L);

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
        SlotSnapshot[] src = ensureSlots(rsn.trim(), System.currentTimeMillis());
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
        List<String> rsns = new ArrayList<>(ledgers.keySet());
        rsns.sort(String.CASE_INSENSITIVE_ORDER);
        return rsns;
    }

    public synchronized int getBuyLimitUsed4h(String rsn, int itemId, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty() || itemId <= 0) {
            return 0;
        }
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        pruneOldLimits(ledger, nowMs);
        long sum = 0L;
        for (LimitEntry entry : ledger.limitEntries) {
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
        long sum = 0L;
        for (FlipRecord rec : getOrLoadLedger(rsn.trim()).flips) {
            if (rec.closedAtMs >= sinceMs) {
                sum = safeAdd(sum, rec.netProfit);
            }
        }
        return sum;
    }

    public synchronized long getDailyPnl(String rsn, long nowMs) {
        return getSessionPnl(rsn, nowMs - ONE_DAY_MS);
    }

    public synchronized long getWeeklyPnl(String rsn, long nowMs) {
        return getSessionPnl(rsn, nowMs - ONE_WEEK_MS);
    }

    public synchronized int getWinsExclMc(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        int wins = 0;
        for (FlipRecord rec : getOrLoadLedger(rsn.trim()).flips) {
            if (!rec.marginCheck && rec.netProfit > 0L) {
                wins++;
            }
        }
        return wins;
    }

    public synchronized int getTotalFlipsExclMc(String rsn) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        int total = 0;
        for (FlipRecord rec : getOrLoadLedger(rsn.trim()).flips) {
            if (!rec.marginCheck) {
                total++;
            }
        }
        return total;
    }

    public synchronized double getWinRatePctExclMc(String rsn) {
        int total = getTotalFlipsExclMc(rsn);
        if (total == 0) {
            return 0.0;
        }
        return ((double) getWinsExclMc(rsn) / (double) total) * 100.0;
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
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        for (FlipRecord rec : ledger.flips) {
            if (flipId.equals(rec.id)) {
                rec.marginCheck = !rec.marginCheck;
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
     * Prunes completed flips for the given RSN by retention age (days) and/or maximum count,
     * persisting atomically if any flips were removed. Values &lt;= 0 mean unlimited.
     *
     * @return number of completed flips pruned
     */
    public synchronized int applyRetention(String rsn, int retentionDays, int maxFlips, long nowMs) {
        if (rsn == null || rsn.trim().isEmpty()) {
            return 0;
        }
        if (retentionDays <= 0 && maxFlips <= 0) {
            return 0;
        }
        RsnLedgerState ledger = getOrLoadLedger(rsn.trim());
        int before = ledger.flips.size();
        if (before == 0) {
            return 0;
        }

        if (retentionDays > 0) {
            long cutoffMs = nowMs - safeMultiply((long) retentionDays, ONE_DAY_MS);
            ledger.flips.removeIf(f -> f == null || f.closedAtMs < cutoffMs);
        }

        if (maxFlips > 0 && ledger.flips.size() > maxFlips) {
            ledger.flips.sort(Comparator.comparingLong(f -> f.closedAtMs));
            int toDrop = ledger.flips.size() - maxFlips;
            ledger.flips.subList(0, toDrop).clear();
        }

        int removed = before - ledger.flips.size();
        if (removed > 0) {
            saveLedger(ledger);
        }
        return removed;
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
        int imported = 0;

        for (ImportedOffer offer : extracted) {
            String key = offer.dedupKey();
            if (!seenKeys.add(key)) {
                continue;
            }
            ledger.importedOfferKeys.add(key);

            if (offer.isBuy) {
                long unitCost = offer.spent > 0L ? (offer.spent / offer.quantity) : offer.price;
                if (unitCost <= 0L) {
                    unitCost = offer.price;
                }
                ledger.openLots.add(new OpenLot(
                        offer.itemId, offer.itemName, unitCost, offer.quantity, offer.quantity, offer.timeMs));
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
                }
                ledger.openLots.removeIf(lot -> lot.remainingQty <= 0);
            }
            imported++;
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
                if (itemObj.has("history") && itemObj.get("history").isJsonObject()) {
                    JsonObject hist = itemObj.getAsJsonObject("history");
                    if (hist.has("standardisedOffers") && hist.get("standardisedOffers").isJsonArray()) {
                        collectOfferArray(hist.getAsJsonArray("standardisedOffers"), fallbackItemId, fallbackName, out);
                    } else if (hist.has("compressedOfferList") && hist.get("compressedOfferList").isJsonArray()) {
                        collectOfferArray(hist.getAsJsonArray("compressedOfferList"), fallbackItemId, fallbackName, out);
                    }
                }
                if (itemObj.has("offers") && itemObj.get("offers").isJsonArray()) {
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
        String stateRaw = readString(o, "state", readString(o, "s", "")).toUpperCase(Locale.ROOT);
        boolean isBuy;
        if ("BOUGHT".equals(stateRaw) || "CANCELLED_BUY".equals(stateRaw)) {
            isBuy = true;
        } else if ("SOLD".equals(stateRaw) || "CANCELLED_SELL".equals(stateRaw)) {
            isBuy = false;
        } else {
            // Skip in-progress or empty offers (BUYING, SELLING, EMPTY)
            return null;
        }

        int qty = readInt(o, "currentQuantityInTrade",
                readInt(o, "cQIT",
                        readInt(o, "filledQty",
                                readInt(o, "quantity",
                                        readInt(o, "totalQuantityInTrade", 0)))));
        if (qty <= 0) {
            return null;
        }

        long price = readLong(o, "price", readLong(o, "p", 0L));
        long spent = readLong(o, "spent", 0L);
        if (price <= 0L && spent <= 0L) {
            return null;
        }
        if (price <= 0L) {
            price = spent / qty;
        }

        long timeMs = readTimestampMs(o);
        String name = readString(o, "itemName", readString(o, "name", fallbackName));
        if (name == null || name.trim().isEmpty()) {
            name = "Item #" + itemId;
        } else {
            name = name.trim();
        }
        return new ImportedOffer(itemId, name, isBuy, stateRaw, price, qty, Math.max(0L, spent), timeMs);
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
                    if (val > 0L && val < 10_000_000_000L) {
                        return val * 1_000L;
                    }
                    return val;
                }
                if (el.getAsJsonPrimitive().isString()) {
                    String s = el.getAsString().trim();
                    try {
                        long val = Long.parseLong(s);
                        return (val > 0L && val < 10_000_000_000L) ? val * 1_000L : val;
                    } catch (NumberFormatException ignored) {
                        try {
                            return Instant.parse(s).toEpochMilli();
                        } catch (RuntimeException ignoredIso) {
                            // Ignore unparseable timestamp string
                        }
                    }
                }
            }
        }
        return System.currentTimeMillis();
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

    private static final class ImportedOffer {
        final int itemId;
        final String itemName;
        final boolean isBuy;
        final String state;
        final long price;
        final int quantity;
        final long spent;
        final long timeMs;

        ImportedOffer(
                int itemId,
                String itemName,
                boolean isBuy,
                String state,
                long price,
                int quantity,
                long spent,
                long timeMs) {
            this.itemId = itemId;
            this.itemName = itemName;
            this.isBuy = isBuy;
            this.state = state;
            this.price = price;
            this.quantity = quantity;
            this.spent = spent;
            this.timeMs = timeMs;
        }

        String dedupKey() {
            return itemId + "|" + state + "|" + price + "|" + quantity + "|" + timeMs;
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

    private SlotSnapshot[] ensureSlots(String rsn, long nowMs) {
        return liveSlots.computeIfAbsent(rsn, k -> {
            SlotSnapshot[] arr = new SlotSnapshot[8];
            for (int i = 0; i < 8; i++) {
                arr[i] = SlotSnapshot.empty(i, nowMs);
            }
            return arr;
        });
    }

    private RsnLedgerState getOrLoadLedger(String rsn) {
        RsnLedgerState existing = ledgers.get(rsn);
        if (existing != null) {
            return existing;
        }
        File file = ledgerFile(rsn);
        if (file.isFile()) {
            RsnLedgerState parsed = readLedgerSafely(file, rsn);
            if (parsed != null) {
                ledgers.put(parsed.rsn, parsed);
                return parsed;
            }
        }
        RsnLedgerState fresh = new RsnLedgerState(rsn);
        ledgers.put(rsn, fresh);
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
                ledgers.put(parsed.rsn.trim(), parsed);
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
