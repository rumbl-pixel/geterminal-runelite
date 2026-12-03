package com.geterminal.model;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-RSN persisted JSON ledger structure stored in ~/.runelite/ge-terminal/<rsn>.json.
 */
public class RsnLedgerState {
    public String rsn;
    public List<OpenLot> openLots = new ArrayList<>();
    public List<FlipRecord> flips = new ArrayList<>();
    public List<Integer> watchlist = new ArrayList<>();
    public List<LimitEntry> limitEntries = new ArrayList<>();
    public List<String> importedOfferKeys = new ArrayList<>();
    public String[] lastOfferFingerprints = new String[8];

    public RsnLedgerState() {
    }

    public RsnLedgerState(String rsn) {
        this.rsn = rsn;
    }
}
