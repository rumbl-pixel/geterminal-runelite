package com.geterminal;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;
import net.runelite.client.config.ConfigSection;

@ConfigGroup("geterminal")
public interface GeTerminalConfig extends Config {
    @ConfigSection(
            name = "Overlays & Panels",
            description = "Toggle individual GE Terminal overlays and sidebar panel",
            position = 0
    )
    String overlaysSection = "overlays";

    @ConfigSection(
            name = "Trading & Radar",
            description = "Flip Radar thresholds and optional GE offer box prefill",
            position = 1
    )
    String tradingSection = "trading";

    @ConfigSection(
            name = "Self-Hosted Sync (Optional)",
            description = "Optional push of completed/cancelled GE trades to your Next.js /api/trades endpoint",
            position = 2
    )
    String syncSection = "sync";

    @ConfigSection(
            name = "History & Retention",
            description = "Flip history retention limits and GE history import settings",
            position = 3
    )
    String historySection = "history";

    @ConfigItem(
            keyName = "showEvidenceCard",
            name = "GE Evidence Card",
            description = "Show live Wiki price corridor, buy limit, and past flips next to the GE setup screen",
            section = overlaysSection,
            position = 0
    )
    default boolean showEvidenceCard() {
        return true;
    }

    @ConfigItem(
            keyName = "showOrderTicket",
            name = "Live Order Ticket",
            description = "Show post-tax profit, ROI %, and exact break-even price while typing GE offers",
            section = overlaysSection,
            position = 1
    )
    default boolean showOrderTicket() {
        return true;
    }

    @ConfigItem(
            keyName = "showSessionStrip",
            name = "Session & 8-Slot Strip",
            description = "Show compact Session/Daily/Weekly P&L, Win Rate, and 8 GE slot monitors",
            section = overlaysSection,
            position = 2
    )
    default boolean showSessionStrip() {
        return true;
    }

    @ConfigItem(
            keyName = "showSidebarPanel",
            name = "Sidebar Panel",
            description = "Show the GE Terminal sidebar with Log, Flips, Watchlist, and Flip Radar",
            section = overlaysSection,
            position = 3
    )
    default boolean showSidebarPanel() {
        return true;
    }

    @ConfigItem(
            keyName = "minRadarVolume",
            name = "Min Hourly Volume",
            description = "Minimum 1h Wiki volume required for Flip Radar candidates",
            section = tradingSection,
            position = 0
    )
    default int minRadarVolume() {
        return 500;
    }

    @ConfigItem(
            keyName = "minRadarMargin",
            name = "Min Post-Tax Margin (GP)",
            description = "Minimum post-tax GP profit per unit required for Flip Radar",
            section = tradingSection,
            position = 1
    )
    default int minRadarMargin() {
        return 10_000;
    }

    @ConfigItem(
            keyName = "maxCapitalPerSlot",
            name = "Max Capital / Slot (GP)",
            description = "Maximum GP deployed per Flip Radar slot",
            section = tradingSection,
            position = 2
    )
    default int maxCapitalPerSlot() {
        return 25_000_000;
    }

    @ConfigItem(
            keyName = "enableClickToFill",
            name = "Click-to-Fill Open Offer Box (Opt-in)",
            description = "Optional: fill suggested price/qty into an already-open GE chat input (never clicks submit)",
            section = tradingSection,
            position = 3
    )
    default boolean enableClickToFill() {
        return false;
    }

    @ConfigItem(
            keyName = "enableSelfHostedSync",
            name = "Enable Self-Hosted Sync",
            description = "POST normalized trade events to your own /api/trades server (off by default)",
            section = syncSection,
            position = 0
    )
    default boolean enableSelfHostedSync() {
        return false;
    }

    @ConfigItem(
            keyName = "syncEndpointUrl",
            name = "Sync Endpoint URL",
            description = "URL of your Next.js /api/trades endpoint",
            section = syncSection,
            position = 1
    )
    default String syncEndpointUrl() {
        return "http://localhost:3000/api/trades";
    }

    @ConfigItem(
            keyName = "syncBearerToken",
            name = "Sync Bearer Token",
            description = "TRADES_INGEST_TOKEN sent in Authorization: Bearer header",
            secret = true,
            section = syncSection,
            position = 2
    )
    default String syncBearerToken() {
        return "";
    }

    @ConfigItem(
            keyName = "enableLocalBridge",
            name = "Local Web Bridge (127.0.0.1, Opt-in)",
            description = "Opt-in: allow allowlisted GE Terminal web app origins to queue flip intents over localhost",
            section = syncSection,
            position = 3
    )
    default boolean enableLocalBridge() {
        return false;
    }

    @ConfigItem(
            keyName = "localBridgePort",
            name = "Local Bridge Port",
            description = "Loopback port (1024-65535) for the GE Terminal web app bridge (default 8477)",
            section = syncSection,
            position = 4
    )
    default int localBridgePort() {
        return 8477;
    }

    @ConfigItem(
            keyName = "localBridgeAllowedOrigins",
            name = "Bridge Allowed Origins",
            description = "Comma-separated browser origins allowed to call the local bridge (e.g. https://your-app.vercel.app)",
            section = syncSection,
            position = 5
    )
    default String localBridgeAllowedOrigins() {
        return "http://localhost:3000,http://127.0.0.1:3000";
    }

    @ConfigItem(
            keyName = "localBridgeToken",
            name = "Local Bridge Token (Optional)",
            description = "Optional shared secret required in X-GE-Terminal-Token header on local bridge requests",
            secret = true,
            section = syncSection,
            position = 6
    )
    default String localBridgeToken() {
        return "";
    }

    @ConfigItem(
            keyName = "historyRetentionDays",
            name = "History Retention (Days)",
            description = "Prune completed flips older than N days (0 = Unlimited)",
            section = historySection,
            position = 0
    )
    default int historyRetentionDays() {
        return 0;
    }

    @ConfigItem(
            keyName = "maxRecordedFlips",
            name = "Max Recorded Flips",
            description = "Keep only the newest N completed flips per RSN (0 = Unlimited)",
            section = historySection,
            position = 1
    )
    default int maxRecordedFlips() {
        return 0;
    }

    @ConfigItem(
            keyName = "autoImportGeHistory",
            name = "Auto-Import GE History",
            description = "Allow backfilling in-game Grand Exchange History trades",
            section = historySection,
            position = 2
    )
    default boolean autoImportGeHistory() {
        return true;
    }
}
