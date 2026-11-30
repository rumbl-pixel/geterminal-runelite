package com.geterminal.overlay;

import com.geterminal.GeTerminalConfig;
import com.geterminal.GeTerminalPlugin;
import com.geterminal.model.FlipLogEngine;
import com.geterminal.model.FlipRecord;
import com.geterminal.model.GeTax;
import com.geterminal.model.PriceSeries;
import com.geterminal.model.SlotSnapshot;
import com.geterminal.model.WikiItemQuote;
import com.geterminal.net.WikiPriceClient;
import com.geterminal.ui.Palette;
import com.geterminal.ui.TerminalKit;
import com.geterminal.ui.TerminalKit.Verdict;
import com.geterminal.ui.chart.ChartDataAdapter;
import com.geterminal.ui.chart.MarginSparkline;
import com.geterminal.ui.chart.PriceChartRenderer;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.List;
import java.util.Locale;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.VarPlayer;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * Displays live OSRS Wiki price corridor, pressure bar, 4h limit, and past flips beside GE offer setup.
 */
public class GeEvidenceOverlay extends Overlay {
    private static final int CARD_W = 292;
    private static final int CARD_H = 342;
    private static final long STALE_SEC = 1800L;

    private final Client client;
    private final GeTerminalPlugin plugin;
    private final GeTerminalConfig config;
    private final FlipLogEngine flipLogEngine;
    private final WikiPriceClient wikiPriceClient;

    @Inject
    public GeEvidenceOverlay(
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
        setPosition(OverlayPosition.DYNAMIC);
        setLayer(OverlayLayer.ABOVE_WIDGETS);
        drawAfterInterface(InterfaceID.GE_OFFERS);
    }

    @Override
    public Dimension render(Graphics2D g) {
        if (!config.showEvidenceCard() || client.getGameState() != GameState.LOGGED_IN) {
            return null;
        }
        Widget offerSetup = client.getWidget(ComponentID.GRAND_EXCHANGE_OFFER_CONTAINER);
        if (offerSetup == null || offerSetup.isHidden()) {
            return null;
        }
        int itemId = client.getVarpValue(VarPlayer.CURRENT_GE_ITEM);
        if (itemId <= 0) {
            return null;
        }

        wikiPriceClient.fetchTimeseriesAsync(itemId, "5m", null);
        WikiItemQuote quote = wikiPriceClient.getQuote(itemId);
        PriceSeries series = wikiPriceClient.getSeries(itemId, "5m");

        // Anchor beside GE window cleanly, clamped inside client canvas
        int canvasW = Math.max(CARD_W + 12, client.getCanvasWidth());
        int canvasH = Math.max(CARD_H + 12, client.getCanvasHeight());
        int x = 12;
        int y = 40;
        Widget geWindow = client.getWidget(ComponentID.GRAND_EXCHANGE_WINDOW_CONTAINER);
        if (geWindow != null && !geWindow.isHidden()) {
            Rectangle bounds = geWindow.getBounds();
            if (bounds != null && bounds.width > 0) {
                int rightCandidate = bounds.x + bounds.width + 8;
                if (rightCandidate + CARD_W <= canvasW - 6) {
                    x = rightCandidate;
                } else {
                    x = Math.max(6, bounds.x - CARD_W - 8);
                }
                y = Math.max(6, Math.min(bounds.y, canvasH - CARD_H - 6));
            }
        }

        String titleName = (quote != null && quote.name != null && !quote.name.isEmpty())
                ? quote.name
                : ("ITEM #" + itemId);
        TerminalKit.drawPanelFrame(
                g, x, y, CARD_W, CARD_H,
                "EVIDENCE // " + titleName.toUpperCase(Locale.ROOT),
                "#" + itemId);

        String rsn = plugin.getActiveRsn();
        SlotSnapshot activeOffer = findActiveSlotForItem(rsn, itemId);
        Long activePrice = activeOffer != null ? activeOffer.price : null;
        String activeLabel = activeOffer != null ? (activeOffer.isSell() ? "SELL" : "BUY") : null;

        int chartX = x + 8;
        int chartY = y + TerminalKit.TITLE_HEIGHT + 8;
        int chartW = CARD_W - 16;
        int chartH = 122;

        ChartDataAdapter.ChartSeries chartSeries = ChartDataAdapter.from(series, quote);
        PriceChartRenderer.Options chartOpts = PriceChartRenderer.Options.compactOverlay();
        long buyBasis = (activeOffer != null && activeOffer.isBuy() && activeOffer.price > 0L)
                ? activeOffer.price
                : (quote != null ? quote.instantBuy : 0L);
        chartOpts.activeBuyPrice = buyBasis;
        if (activeOffer != null && activeOffer.isSell() && activeOffer.price > 0L) {
            chartOpts.activeSellPrice = activeOffer.price;
        }
        chartOpts.breakEvenPrice = buyBasis > 0L ? GeTax.breakEvenSellPrice(itemId, buyBasis) : 0L;

        PriceChartRenderer.render(g, new Rectangle(chartX, chartY, chartW, 96), chartSeries, chartOpts);
        MarginSparkline.render(g, new Rectangle(chartX, chartY + 98, chartW, 24), chartSeries);

        int px = x + 10;
        int pw = CARD_W - 20;
        int cy = chartY + chartH + 8;

        long nowMs = System.currentTimeMillis();
        long nowSec = nowMs / 1000L;
        Verdict verdict = Verdict.STALE;
        if (quote != null && !quote.isStale(nowSec, STALE_SEC)) {
            if (activeOffer != null && activeOffer.isBuy() && quote.instantBuy > 0L && activeOffer.price < quote.instantBuy) {
                verdict = Verdict.UNDERCUT;
            } else if (activeOffer != null && activeOffer.isSell() && quote.instantSell > 0L && activeOffer.price > quote.instantSell) {
                verdict = Verdict.UNDERCUT;
            } else {
                verdict = Verdict.COMPETITIVE;
            }
        }
        int chipW = TerminalKit.drawVerdictChip(g, px, cy, verdict);
        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        String volTxt = quote != null ? "1H VOL " + TerminalKit.formatGp(quote.vol1h()) : "LOADING WIKI...";
        g.drawString(volTxt, px + chipW + 8, cy + 11);
        cy += 21;

        long sell = quote != null ? quote.instantSell : 0L;
        long buy = quote != null ? quote.instantBuy : 0L;
        long margin = quote != null ? quote.netMargin() : 0L;
        TerminalKit.drawTabularRow(g, px, cy, pw, "INSTANT SELL (HIGH)",
                sell > 0 ? TerminalKit.formatExactGp(sell) : "--", Palette.AMBER_HIGHLIGHT);
        cy += 17;
        TerminalKit.drawTabularRow(g, px, cy, pw, "INSTANT BUY (LOW)",
                buy > 0 ? TerminalKit.formatExactGp(buy) : "--", Palette.PROFIT_GREEN);
        cy += 17;
        TerminalKit.drawTabularRow(g, px, cy, pw, "NET SPREAD",
                quote != null ? TerminalKit.formatSignedGp(margin) + " (" + TerminalKit.formatPercent(quote.roiPct()) + ")" : "--",
                margin >= 0 ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
        cy += 19;

        TerminalKit.drawDivider(g, px, cy, pw);
        cy += 6;

        long hVol = quote != null ? quote.highVol1h : 0L;
        long lVol = quote != null ? quote.lowVol1h : 0L;
        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString("1H PRESSURE (" + TerminalKit.formatGp(hVol) + " B / " + TerminalKit.formatGp(lVol) + " S)", px, cy + 8);
        cy += 12;
        TerminalKit.drawPressureBar(g, px, cy, pw, 6, hVol, lVol);
        cy += 12;

        int limitMax = quote != null ? quote.buyLimit : 0;
        int limitUsed = flipLogEngine.getBuyLimitUsed4h(rsn, itemId, nowMs);
        g.setColor(Palette.MUTED_LABEL);
        g.drawString("4H LIMIT (" + limitUsed + " / " + (limitMax > 0 ? limitMax : "?") + ")", px, cy + 8);
        cy += 12;
        double limitRatio = limitMax > 0 ? (double) limitUsed / (double) limitMax : 0.0;
        TerminalKit.drawProgressBar(g, px, cy, pw, 6, limitRatio, Palette.AMBER_PRIMARY, false);
        cy += 14;

        TerminalKit.drawDivider(g, px, cy, pw);
        cy += 12;

        g.setFont(TerminalKit.FONT_MICRO);
        g.setColor(Palette.AMBER_PRIMARY);
        g.drawString("PAST FLIPS (" + (rsn != null ? rsn : "--") + ")", px, cy);
        cy += 12;

        List<FlipRecord> past = flipLogEngine.getRecentFlipsForItem(rsn, itemId, 3);
        if (past.isEmpty()) {
            g.setColor(Palette.DIM_TEXT);
            g.drawString("No completed flips recorded on this item yet", px, cy + 4);
        } else {
            FontMetrics fm = g.getFontMetrics();
            for (FlipRecord rec : past) {
                if (cy + 12 >= y + CARD_H - 4) {
                    break;
                }
                g.setColor(Palette.MUTED_LABEL);
                g.drawString("x" + rec.quantity + "  " + TerminalKit.formatGp(rec.buyUnitPrice)
                        + "->" + TerminalKit.formatGp(rec.sellUnitPrice), px, cy + 6);
                String profitStr = TerminalKit.formatSignedGp(rec.netProfit) + (rec.marginCheck ? " [MC]" : "");
                g.setColor(rec.netProfit >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
                g.drawString(profitStr, px + pw - fm.stringWidth(profitStr), cy + 6);
                cy += 13;
            }
        }

        return null;
    }

    private SlotSnapshot findActiveSlotForItem(String rsn, int itemId) {
        if (rsn == null || rsn.isEmpty()) {
            return null;
        }
        for (SlotSnapshot s : flipLogEngine.getSlots(rsn)) {
            if (!s.isEmpty() && s.itemId == itemId) {
                return s;
            }
        }
        return null;
    }
}
