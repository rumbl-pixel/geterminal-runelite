package com.geterminal;

import com.geterminal.model.FlipLogEngine;
import com.geterminal.model.TradeEvent;
import com.geterminal.net.LocalBridgeServer;
import com.geterminal.net.SelfHostedSyncClient;
import com.geterminal.net.WikiPriceClient;
import com.geterminal.overlay.GeEvidenceOverlay;
import com.geterminal.overlay.OrderTicketOverlay;
import com.geterminal.overlay.SessionStripOverlay;
import com.geterminal.ui.GeTerminalPanel;
import com.geterminal.ui.Palette;
import com.google.gson.Gson;
import com.google.inject.Provides;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.inject.Inject;
import javax.swing.SwingUtilities;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.GrandExchangeOffer;
import net.runelite.api.ItemComposition;
import net.runelite.api.Player;
import net.runelite.api.VarClientStr;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.GrandExchangeOfferChanged;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.RuneLite;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.ConfigChanged;
import net.runelite.client.game.ItemManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayManager;
import okhttp3.OkHttpClient;

@Slf4j
@PluginDescriptor(
        name = "GE Terminal",
        description = "Bloomberg-style Grand Exchange terminal overlays, exact 2% tax ticket, and multi-RSN FIFO ledger",
        tags = {"grand", "exchange", "ge", "flipping", "merchanting", "terminal"}
)
public class GeTerminalPlugin extends Plugin {
    @Inject
    private Client client;

    @Inject
    private GeTerminalConfig config;

    @Inject
    private OverlayManager overlayManager;

    @Inject
    private ClientToolbar clientToolbar;

    @Inject
    private ClientThread clientThread;

    @Inject
    private ItemManager itemManager;

    @Inject
    private OkHttpClient okHttpClient;

    @Inject
    private Gson gson;

    @Inject
    private ScheduledExecutorService executor;

    private FlipLogEngine flipLogEngine;
    private WikiPriceClient wikiPriceClient;
    private SelfHostedSyncClient syncClient;
    private LocalBridgeServer localBridgeServer;

    private GeEvidenceOverlay evidenceOverlay;
    private OrderTicketOverlay orderTicketOverlay;
    private SessionStripOverlay sessionStripOverlay;
    private GeTerminalPanel panel;
    private NavigationButton navButton;

    private ScheduledFuture<?> wikiPollTask;
    private ScheduledFuture<?> activeTimerTask;

    private volatile String activeRsn = "";
    private volatile boolean loggedIn = false;
    private volatile boolean navAdded = false;
    private volatile long sessionStartMs;
    private final AtomicLong activeElapsedMs = new AtomicLong(0L);

    @Provides
    GeTerminalConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(GeTerminalConfig.class);
    }

    @Override
    protected void startUp() {
        sessionStartMs = System.currentTimeMillis();
        activeElapsedMs.set(0L);
        loggedIn = false;
        navAdded = false;

        File storageDir = new File(RuneLite.RUNELITE_DIR, "ge-terminal");
        flipLogEngine = new FlipLogEngine(storageDir, gson);
        applyRetentionAll();
        wikiPriceClient = new WikiPriceClient(okHttpClient, gson);
        syncClient = new SelfHostedSyncClient(okHttpClient, gson);

        if (config.enableLocalBridge()) {
            localBridgeServer = new LocalBridgeServer(gson, () -> activeRsn, queued -> {
                log.info("Queued flip from web app: {} (id={}) buy={} sell={} qty={}",
                        queued.itemName, queued.itemId, queued.buyPrice, queued.sellPrice, queued.quantity);
                refreshPanelSafe();
            });
            try {
                localBridgeServer.start(config.localBridgePort());
            } catch (Throwable ex) {
                log.warn("Could not start local bridge on 127.0.0.1:{}: {}", config.localBridgePort(), ex.getMessage());
            }
        }

        evidenceOverlay = new GeEvidenceOverlay(client, this, config, flipLogEngine, wikiPriceClient);
        orderTicketOverlay = new OrderTicketOverlay(client, this, config, flipLogEngine, wikiPriceClient);
        sessionStripOverlay = new SessionStripOverlay(client, this, config, flipLogEngine, wikiPriceClient);

        overlayManager.add(evidenceOverlay);
        overlayManager.add(orderTicketOverlay);
        overlayManager.add(sessionStripOverlay);

        panel = new GeTerminalPanel(this, config, flipLogEngine, wikiPriceClient);
        navButton = NavigationButton.builder()
                .tooltip("GE Terminal")
                .icon(buildTerminalIcon())
                .priority(6)
                .panel(panel)
                .build();
        if (config.showSidebarPanel()) {
            clientToolbar.addNavigation(navButton);
            navAdded = true;
        }

        wikiPriceClient.refreshAllAsync(this::refreshPanelSafe);
        wikiPollTask = executor.scheduleAtFixedRate(
                () -> {
                    try {
                        WikiPriceClient wc = wikiPriceClient;
                        if (wc != null) {
                            wc.refreshAllAsync(this::refreshPanelSafe);
                        }
                    } catch (Throwable ex) {
                        log.debug("Wiki poll task error: {}", ex.getMessage());
                    }
                },
                60, 60, TimeUnit.SECONDS);

        activeTimerTask = executor.scheduleAtFixedRate(
                () -> {
                    try {
                        if (loggedIn) {
                            activeElapsedMs.addAndGet(1_000L);
                        }
                    } catch (Throwable ex) {
                        log.debug("Active timer task error: {}", ex.getMessage());
                    }
                },
                1, 1, TimeUnit.SECONDS);

        clientThread.invokeLater(() -> {
            loggedIn = client.getGameState() == GameState.LOGGED_IN;
            capturePlayerName();
            refreshPanelSafe();
        });
        log.info("GE Terminal started (display-only, local-first)");
    }

    @Override
    protected void shutDown() {
        loggedIn = false;
        activeRsn = "";

        if (wikiPollTask != null) {
            wikiPollTask.cancel(true);
            wikiPollTask = null;
        }
        if (activeTimerTask != null) {
            activeTimerTask.cancel(true);
            activeTimerTask = null;
        }
        if (wikiPriceClient != null) {
            wikiPriceClient.shutdown();
            wikiPriceClient = null;
        }
        if (syncClient != null) {
            syncClient.shutdown();
            syncClient = null;
        }
        if (localBridgeServer != null) {
            localBridgeServer.stop();
            localBridgeServer = null;
        }
        if (overlayManager != null) {
            if (evidenceOverlay != null) overlayManager.remove(evidenceOverlay);
            if (orderTicketOverlay != null) overlayManager.remove(orderTicketOverlay);
            if (sessionStripOverlay != null) overlayManager.remove(sessionStripOverlay);
        }
        evidenceOverlay = null;
        orderTicketOverlay = null;
        sessionStripOverlay = null;

        if (clientToolbar != null && navButton != null && navAdded) {
            clientToolbar.removeNavigation(navButton);
        }
        navAdded = false;
        navButton = null;
        panel = null;
        log.info("GE Terminal stopped");
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        GameState state = event.getGameState();
        if (state == GameState.LOGIN_SCREEN || state == GameState.LOGIN_SCREEN_AUTHENTICATOR) {
            loggedIn = false;
            activeRsn = "";
            refreshPanelSafe();
            return;
        }
        if (state == GameState.LOGGED_IN) {
            boolean wasLoggedIn = loggedIn;
            loggedIn = true;
            String prevRsn = activeRsn;
            capturePlayerName();
            if (!wasLoggedIn || (!prevRsn.isEmpty() && !prevRsn.equals(activeRsn))) {
                sessionStartMs = System.currentTimeMillis();
                activeElapsedMs.set(0L);
            }
            refreshPanelSafe();
        }
    }

    @Subscribe
    public void onGameTick(GameTick tick) {
        if (activeRsn.isEmpty()) {
            capturePlayerName();
            if (!activeRsn.isEmpty()) {
                refreshPanelSafe();
            }
        }
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (!"geterminal".equals(event.getGroup())) {
            return;
        }
        if ("showSidebarPanel".equals(event.getKey()) && clientToolbar != null && navButton != null) {
            final boolean show = config.showSidebarPanel();
            final NavigationButton btn = navButton;
            SwingUtilities.invokeLater(() -> {
                if (show && !navAdded) {
                    clientToolbar.addNavigation(btn);
                    navAdded = true;
                } else if (!show && navAdded) {
                    clientToolbar.removeNavigation(btn);
                    navAdded = false;
                }
            });
        }
        if ("historyRetentionDays".equals(event.getKey()) || "maxRecordedFlips".equals(event.getKey())) {
            applyRetentionAll();
        }
        refreshPanelSafe();
    }

    @Subscribe
    public void onGrandExchangeOfferChanged(GrandExchangeOfferChanged event) {
        if (client.getGameState() != GameState.LOGGED_IN) {
            return;
        }
        capturePlayerName();
        String rsn = activeRsn;
        GrandExchangeOffer offer = event.getOffer();
        if (rsn == null || rsn.isEmpty() || offer == null || flipLogEngine == null) {
            return;
        }

        int itemId = offer.getItemId();
        String itemName = "";
        if (itemId > 0) {
            ItemComposition comp = itemManager.getItemComposition(itemId);
            itemName = comp != null && comp.getName() != null ? comp.getName() : ("Item #" + itemId);
        }

        long offerPrice = Math.max(0L, offer.getPrice());
        long offerSpent = resolveOfferSpent(offer.getSpent(), offerPrice, offer.getQuantitySold());

        Optional<TradeEvent> maybeTrade = flipLogEngine.onOfferChanged(
                rsn,
                event.getSlot(),
                itemId,
                itemName,
                offer.getState(),
                offerPrice,
                offer.getTotalQuantity(),
                offer.getQuantitySold(),
                offerSpent,
                System.currentTimeMillis());

        if (maybeTrade.isPresent()) {
            flipLogEngine.applyRetention(
                    rsn, config.historyRetentionDays(), config.maxRecordedFlips(), System.currentTimeMillis());
            if (syncClient != null) {
                syncClient.postTradeAsync(config, maybeTrade.get());
            }
        }
        refreshPanelSafe();
    }

    /**
     * Normalizes RuneLite's 64-bit GE spent total, recovering cleanly from zero-spent edge cases
     * or sign-extended negative 32-bit overflow values on >2.147B offers.
     */
    static long resolveOfferSpent(long rawSpent, long rawPrice, int filledQty) {
        long price = Math.max(0L, rawPrice);
        long spent = rawSpent >= 0L ? rawSpent : Integer.toUnsignedLong((int) rawSpent);
        if (filledQty > 0 && price > 0L) {
            try {
                long expectedGross = Math.multiplyExact(price, (long) filledQty);
                if (spent == 0L || (expectedGross > 0xFFFFFFFFL && rawSpent < 0L && spent < expectedGross / 2L)) {
                    return expectedGross;
                }
            } catch (ArithmeticException overflow) {
                return spent > 0L ? spent : Long.MAX_VALUE;
            }
        }
        return spent;
    }

    /**
     * Opt-in helper (off by default) that writes a suggested integer into an already-open GE chat input box.
     */
    public void fillOpenGeInput(long value) {
        if (!config.enableClickToFill() || value <= 0L || value > Integer.MAX_VALUE) {
            return;
        }
        clientThread.invokeLater(() -> {
            if (client.getGameState() != GameState.LOGGED_IN) {
                return;
            }
            Widget input = client.getWidget(ComponentID.CHATBOX_FULL_INPUT);
            Widget title = client.getWidget(ComponentID.CHATBOX_TITLE);
            if (input == null || input.isHidden() || title == null || title.isHidden()) {
                return;
            }
            String prompt = title.getText() != null ? title.getText().toLowerCase(Locale.ROOT) : "";
            if (!prompt.contains("price") && !prompt.contains("many") && !prompt.contains("wish")) {
                return;
            }
            String text = String.valueOf(value);
            client.setVarcStrValue(VarClientStr.INPUT_TEXT, text);
            input.setText(text + "*");
        });
    }

    private void applyRetentionAll() {
        FlipLogEngine engine = flipLogEngine;
        if (engine == null || config == null) {
            return;
        }
        int days = config.historyRetentionDays();
        int maxFlips = config.maxRecordedFlips();
        if (days <= 0 && maxFlips <= 0) {
            return;
        }
        long nowMs = System.currentTimeMillis();
        for (String rsn : engine.listKnownRsns()) {
            engine.applyRetention(rsn, days, maxFlips, nowMs);
        }
    }

    private void refreshPanelSafe() {
        GeTerminalPanel p = panel;
        if (p != null) {
            p.refresh();
        }
    }

    public String getActiveRsn() {
        return activeRsn;
    }

    public long getSessionStartMs() {
        return sessionStartMs;
    }

    public long getActiveElapsedMs() {
        return activeElapsedMs.get();
    }

    private void capturePlayerName() {
        if (client.getGameState() != GameState.LOGGED_IN) {
            return;
        }
        Player local = client.getLocalPlayer();
        if (local != null && local.getName() != null && !local.getName().trim().isEmpty()) {
            activeRsn = local.getName().trim();
        }
    }

    private static BufferedImage buildTerminalIcon() {
        BufferedImage img = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = img.createGraphics();
        g.setColor(Palette.CANVAS_BG);
        g.fillRect(0, 0, 16, 16);
        g.setColor(Palette.AMBER_PRIMARY);
        g.drawRect(0, 0, 15, 15);
        g.setColor(Palette.PROFIT_GREEN);
        g.fillRect(3, 9, 2, 4);
        g.setColor(Palette.AMBER_HIGHLIGHT);
        g.fillRect(7, 6, 2, 7);
        g.setColor(Palette.PROFIT_GREEN);
        g.fillRect(11, 3, 2, 10);
        g.dispose();
        return img;
    }
}
