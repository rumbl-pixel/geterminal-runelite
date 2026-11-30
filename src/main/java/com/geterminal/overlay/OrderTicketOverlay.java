package com.geterminal.overlay;

import com.geterminal.GeTerminalConfig;
import com.geterminal.GeTerminalPlugin;
import com.geterminal.model.FlipLogEngine;
import com.geterminal.model.GeInputParser;
import com.geterminal.model.GeTax;
import com.geterminal.model.WikiItemQuote;
import com.geterminal.net.WikiPriceClient;
import com.geterminal.ui.Palette;
import com.geterminal.ui.TerminalKit;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.Locale;
import javax.inject.Inject;
import net.runelite.api.Client;
import net.runelite.api.GameState;
import net.runelite.api.VarClientStr;
import net.runelite.api.VarPlayer;
import net.runelite.api.Varbits;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.ComponentID;
import net.runelite.api.widgets.Widget;
import net.runelite.client.ui.overlay.Overlay;
import net.runelite.client.ui.overlay.OverlayLayer;
import net.runelite.client.ui.overlay.OverlayPosition;

/**
 * Live post-tax order ticket beside the GE offer setup screen, updating as the player types.
 */
public class OrderTicketOverlay extends Overlay {
    private static final int TICKET_W = 292;
    private static final int TICKET_H = 148;

    private final Client client;
    private final GeTerminalPlugin plugin;
    private final GeTerminalConfig config;
    private final FlipLogEngine flipLogEngine;
    private final WikiPriceClient wikiPriceClient;

    @Inject
    public OrderTicketOverlay(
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
        if (!config.showOrderTicket() || client.getGameState() != GameState.LOGGED_IN) {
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

        boolean isSell = client.getVarbitValue(Varbits.GE_OFFER_CREATION_TYPE) == 1;
        long price = Integer.toUnsignedLong(client.getVarbitValue(VarbitID.GE_PRICE_CUSTOM));
        long qty = Integer.toUnsignedLong(client.getVarbitValue(VarbitID.GE_NEWOFFER_QUANTITY));

        // Live override while typing inside the GE chatbox numeric input
        Widget chatInput = client.getWidget(ComponentID.CHATBOX_FULL_INPUT);
        Widget chatTitle = client.getWidget(ComponentID.CHATBOX_TITLE);
        if (chatInput != null && !chatInput.isHidden() && chatTitle != null && !chatTitle.isHidden()) {
            String prompt = chatTitle.getText() != null
                    ? chatTitle.getText().toLowerCase(Locale.ROOT)
                    : "";
            String rawTyped = client.getVarcStrValue(VarClientStr.INPUT_TEXT);
            if (rawTyped == null || rawTyped.trim().isEmpty()) {
                rawTyped = chatInput.getText();
            }
            long typed = GeInputParser.parseGpInput(rawTyped);
            if (typed > 0L) {
                if (prompt.contains("price")) {
                    price = typed;
                } else if (prompt.contains("many") || prompt.contains("wish")) {
                    qty = typed;
                }
            }
        }

        WikiItemQuote quote = wikiPriceClient.getQuote(itemId);
        String rsn = plugin.getActiveRsn();

        // Anchor directly below GeEvidenceOverlay (or beside GE window if Evidence Card is hidden)
        int canvasW = Math.max(TICKET_W + 12, client.getCanvasWidth());
        int canvasH = Math.max(TICKET_H + 12, client.getCanvasHeight());
        int x = 12;
        int y = config.showEvidenceCard() ? Math.min(390, canvasH - TICKET_H - 6) : 40;
        Widget geWindow = client.getWidget(ComponentID.GRAND_EXCHANGE_WINDOW_CONTAINER);
        if (geWindow != null && !geWindow.isHidden()) {
            Rectangle bounds = geWindow.getBounds();
            if (bounds != null && bounds.width > 0) {
                int rightCandidate = bounds.x + bounds.width + 8;
                if (rightCandidate + TICKET_W <= canvasW - 6) {
                    x = rightCandidate;
                } else {
                    x = Math.max(6, bounds.x - TICKET_W - 8);
                }
                int baseTop = Math.max(6, bounds.y);
                int desiredY = config.showEvidenceCard() ? baseTop + 348 : baseTop;
                y = Math.max(6, Math.min(desiredY, canvasH - TICKET_H - 6));
            }
        }

        TerminalKit.drawPanelFrame(
                g, x, y, TICKET_W, TICKET_H,
                "ORDER TICKET // " + (isSell ? "SELL" : "BUY"),
                "64-BIT TAX");

        int px = x + 10;
        int pw = TICKET_W - 20;
        int cy = y + TerminalKit.TITLE_HEIGHT + 10;

        long grossTotal = safeMultiply(price, qty);
        TerminalKit.drawTabularRow(g, px, cy, pw,
                (isSell ? "ASK " : "BID ") + String.format("%,d x %s", qty, TerminalKit.formatGp(price)),
                grossTotal >= 0L ? TerminalKit.formatGp(grossTotal) : "OVERFLOW",
                Palette.AMBER_HIGHLIGHT);
        cy += 19;

        long referenceOpposite = 0L;
        String refLabel;
        if (isSell) {
            long lotCost = flipLogEngine.getLatestOpenBuyCost(rsn, itemId);
            if (lotCost > 0L) {
                referenceOpposite = lotCost;
                refLabel = "FIFO COST BASIS";
            } else if (quote != null && quote.instantBuy > 0L) {
                referenceOpposite = quote.instantBuy;
                refLabel = "WIKI BUY BASIS";
            } else {
                refLabel = "COST BASIS";
            }
        } else {
            if (quote != null && quote.instantSell > 0L) {
                referenceOpposite = quote.instantSell;
                refLabel = "WIKI TARGET SELL";
            } else {
                refLabel = "TARGET SELL";
            }
        }

        TerminalKit.drawTabularRow(g, px, cy, pw, refLabel,
                referenceOpposite > 0L ? TerminalKit.formatExactGp(referenceOpposite) : "--",
                Palette.MUTED_LABEL);
        cy += 19;

        long sellSidePrice = isSell ? price : referenceOpposite;
        long buySidePrice = isSell ? referenceOpposite : price;
        long unitTax = sellSidePrice > 0L ? GeTax.taxPerItem(itemId, sellSidePrice) : 0L;
        long totalTax = (sellSidePrice > 0L && qty > 0L)
                ? safeMultiply(unitTax, qty)
                : 0L;
        String taxSuffix = (sellSidePrice > 0L && GeTax.isExempt(itemId, sellSidePrice))
                ? " (EXEMPT)"
                : (unitTax >= GeTax.TAX_CAP_PER_ITEM ? " (5M CAP)" : " (2%)");

        TerminalKit.drawTabularRow(g, px, cy, pw, "GE SELL TAX" + taxSuffix,
                totalTax >= 0L ? "-" + TerminalKit.formatGp(totalTax) : "OVERFLOW",
                Palette.AMBER_PRIMARY);
        cy += 19;

        if (buySidePrice > 0L && sellSidePrice > 0L && qty > 0L) {
            try {
                long netProfit = GeTax.netFlipProfit(itemId, buySidePrice, sellSidePrice, qty);
                double roi = GeTax.roiPercent(itemId, buySidePrice, sellSidePrice);
                TerminalKit.drawTabularRow(g, px, cy, pw,
                        "EST. NET PROFIT",
                        TerminalKit.formatSignedGp(netProfit) + " (" + TerminalKit.formatPercent(roi) + ")",
                        netProfit >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED);
            } catch (ArithmeticException overflow) {
                TerminalKit.drawTabularRow(g, px, cy, pw, "EST. NET PROFIT", "OVERFLOW", Palette.LOSS_RED);
            }
        } else {
            TerminalKit.drawTabularRow(g, px, cy, pw, "EST. NET PROFIT", "--", Palette.DIM_TEXT);
        }
        cy += 19;

        long breakEvenBasis = isSell ? referenceOpposite : price;
        long breakEven = breakEvenBasis > 0L ? GeTax.breakEvenSellPrice(itemId, breakEvenBasis) : 0L;
        TerminalKit.drawTabularRow(g, px, cy, pw, "BREAK-EVEN SELL",
                breakEven > 0L ? TerminalKit.formatExactGp(breakEven) : "--",
                Palette.AMBER_HIGHLIGHT);

        return null;
    }

    private static long safeMultiply(long a, long b) {
        if (a <= 0L || b <= 0L) {
            return 0L;
        }
        try {
            return Math.multiplyExact(a, b);
        } catch (ArithmeticException ex) {
            return -1L;
        }
    }
}
