package com.geterminal.overlay;

import com.geterminal.GeTerminalConfig;
import com.geterminal.GeTerminalPlugin;
import com.geterminal.model.FlipLogEngine;
import com.geterminal.model.SlotSnapshot;
import com.geterminal.model.WikiItemQuote;
import com.geterminal.net.WikiPriceClient;
import com.geterminal.ui.Palette;
import com.geterminal.ui.TerminalKit;
import com.geterminal.ui.TerminalKit.Verdict;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.util.Locale;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * Compact terminal strip showing Session/Daily/Weekly P&L, Win Rate (excl. MC), GP/hr, and 8 GE slots.
 */
public class SessionStripOverlay extends Overlay {
    private static final int STRIP_W = 544;
    private static final int STRIP_H = 126;
    private static final long FILL_FLASH_MS = 15_000L;
    private static final long STALE_SEC = 1800L;

    private final Client client;
    private final GeTerminalPlugin plugin;
    private final GeTerminalConfig config;
    private final FlipLogEngine flipLogEngine;
    private final WikiPriceClient wikiPriceClient;

    @Inject
    public SessionStripOverlay(
            Client client,
            GeTerminalPlugin plugin,
            GeTerminalConfig config,
            FlipLogEngine flipLogEngine,
            WikiPriceClient wikiPriceClient) {
        this.client = client;
        this.plugin = plugin;
        this.config = config;
        this.flipLogEngine = flipLogEngine;
        this.wikiPriceClient = wikiPriceClient;
        setPosition(OverlayPosition.TOP_LEFT);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
        setMovable(true);
        setSnappable(true);
    }

    @Override
    public Dimension render(Graphics2D g) {
        if (!config.showSessionStrip() || client.getGameState() != GameState.LOGGED_IN) {
            return null;
        }
        String rsn = plugin.getActiveRsn();
        if (rsn == null || rsn.isEmpty()) {
            return null;
        }

        long nowMs = System.currentTimeMillis();
        long nowSec = nowMs / 1000L;
        long sessionStart = plugin.getSessionStartMs();
        long activeMs = plugin.getActiveElapsedMs();

        long sessionPnl = flipLogEngine.getSessionPnl(rsn, sessionStart);
        long dailyPnl = flipLogEngine.getDailyPnl(rsn, nowMs);
        long weeklyPnl = flipLogEngine.getWeeklyPnl(rsn, nowMs);
        int wins = flipLogEngine.getWinsExclMc(rsn);
        int totalFlips = flipLogEngine.getTotalFlipsExclMc(rsn);
        double winRate = flipLogEngine.getWinRatePctExclMc(rsn);
        long gpHr = flipLogEngine.getActiveGpPerHour(rsn, sessionStart, activeMs);

        TerminalKit.drawPanelFrame(
                g, 0, 0, STRIP_W, STRIP_H,
                "GE TERMINAL // " + rsn.toUpperCase(Locale.ROOT),
                config.enableSelfHostedSync() ? "SYNC: ON" : "LOCAL");

        int kpiW = (STRIP_W - 22) / 5;
        int kpiY = 29;
        drawMiniKpi(g, 7, kpiY, kpiW, "SESSION", TerminalKit.formatSignedGp(sessionPnl),
                sessionPnl >= 0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
        drawMiniKpi(g, 7 + (kpiW + 2), kpiY, kpiW, "DAILY", TerminalKit.formatSignedGp(dailyPnl),
                dailyPnl >= 0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
        drawMiniKpi(g, 7 + (kpiW + 2) * 2, kpiY, kpiW, "WEEKLY", TerminalKit.formatSignedGp(weeklyPnl),
                weeklyPnl >= 0 ? Palette.AMBER_HIGHLIGHT : Palette.LOSS_RED);
        drawMiniKpi(g, 7 + (kpiW + 2) * 3, kpiY, kpiW, "WIN% EX-MC",
                String.format(Locale.US, "%.0f%% (%d/%d)", winRate, wins, totalFlips), Palette.AMBER_PRIMARY);
        drawMiniKpi(g, 7 + (kpiW + 2) * 4, kpiY, kpiW, "ACTIVE GP/HR",
                TerminalKit.formatSignedGp(gpHr) + "/h",
                gpHr > 0 ? Palette.PROFIT_GREEN : (gpHr < 0 ? Palette.LOSS_RED : Palette.MUTED_LABEL));

        SlotSnapshot[] slots = flipLogEngine.getSlots(rsn);
        int slotY = 66;
        int slotH = 54;
        int gap = 4;
        int slotW = (STRIP_W - 14 - gap * 7) / 8;

        for (int i = 0; i < 8; i++) {
            SlotSnapshot s = slots[i];
            int sx = 7 + i * (slotW + gap);
            boolean flash = !s.isEmpty() && s.isFlashActive(nowMs, FILL_FLASH_MS);

            g.setColor(flash ? Palette.FILL_FLASH : Palette.CANVAS_BG);
            g.fillRect(sx, slotY, slotW, slotH);
            g.setColor(flash ? Palette.PROFIT_GREEN : Palette.HAIRLINE_BORDER);
            g.drawRect(sx, slotY, slotW - 1, slotH - 1);

            g.setFont(TerminalKit.FONT_MICRO);
            FontMetrics fm = g.getFontMetrics();
            if (s.isEmpty()) {
                g.setColor(Palette.DIM_TEXT);
                g.drawString(TerminalKit.clipText(fm, "S" + (i + 1) + " EMPTY", slotW - 8), sx + 4, slotY + 13);
                continue;
            }

            String side = s.isSell() ? "SELL" : "BUY";
            g.setColor(s.isSell() ? Palette.PROFIT_GREEN : Palette.AMBER_PRIMARY);
            g.drawString("S" + (i + 1) + " " + side, sx + 4, slotY + 12);

            String age = formatAge(nowMs - s.openedAtMs);
            g.setColor(Palette.DIM_TEXT);
            g.drawString(age, sx + slotW - fm.stringWidth(age) - 4, slotY + 12);

            String rawName = s.itemName != null ? s.itemName : ("Item #" + s.itemId);
            g.setColor(Palette.AMBER_HIGHLIGHT);
            g.drawString(TerminalKit.clipText(fm, rawName, slotW - 8), sx + 4, slotY + 25);

            double ratio = s.totalQty > 0 ? (double) s.filledQty / (double) s.totalQty : 0.0;
            TerminalKit.drawProgressBar(
                    g, sx + 4, slotY + 29, slotW - 8, 5,
                    ratio, s.isSell() ? Palette.PROFIT_GREEN : Palette.AMBER_PRIMARY, flash);

            Verdict verdict = computeVerdict(s, nowSec);
            Color vColor = verdict == Verdict.COMPETITIVE
                    ? Palette.PROFIT_GREEN
                    : (verdict == Verdict.UNDERCUT ? Palette.LOSS_RED : Palette.MUTED_LABEL);
            g.setColor(vColor);
            String shortTag = verdict == Verdict.COMPETITIVE ? "OK" : (verdict == Verdict.UNDERCUT ? "CUT" : "OLD");
            String footer = TerminalKit.clipText(fm, shortTag + " " + TerminalKit.formatGp(s.price), slotW - 8);
            g.drawString(footer, sx + 4, slotY + 47);
        }

        return new Dimension(STRIP_W, STRIP_H);
    }

    private Verdict computeVerdict(SlotSnapshot slot, long nowSec) {
        WikiItemQuote quote = wikiPriceClient.getQuote(slot.itemId);
        if (quote == null || quote.isStale(nowSec, STALE_SEC)) {
            return Verdict.STALE;
        }
        if (slot.isBuy() && quote.instantBuy > 0L && slot.price < quote.instantBuy) {
            return Verdict.UNDERCUT;
        }
        if (slot.isSell() && quote.instantSell > 0L && slot.price > quote.instantSell) {
            return Verdict.UNDERCUT;
        }
        return Verdict.COMPETITIVE;
    }

    private void drawMiniKpi(Graphics2D g, int x, int y, int w, String label, String val, Color col) {
        g.setColor(Palette.CANVAS_BG);
        g.fillRect(x, y, w, 32);
        g.setColor(Palette.HAIRLINE_BORDER);
        g.drawRect(x, y, w - 1, 31);
        g.setFont(TerminalKit.FONT_MICRO);
        FontMetrics microFm = g.getFontMetrics();
        g.setColor(Palette.MUTED_LABEL);
        g.drawString(TerminalKit.clipText(microFm, label, w - 10), x + 5, y + 11);
        g.setFont(TerminalKit.FONT_BODY);
        FontMetrics bodyFm = g.getFontMetrics();
        g.setColor(col);
        g.drawString(TerminalKit.clipText(bodyFm, val, w - 10), x + 5, y + 26);
    }

    private static String formatAge(long elapsedMs) {
        long mins = Math.max(0L, elapsedMs / 60_000L);
        if (mins >= 60L) {
            return (mins / 60L) + "h";
        }
        return mins + "m";
    }
}
