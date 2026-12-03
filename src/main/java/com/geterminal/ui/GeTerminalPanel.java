package com.geterminal.ui;

import com.geterminal.GeTerminalConfig;
import com.geterminal.GeTerminalPlugin;
import com.geterminal.model.FlipLogEngine;
import com.geterminal.model.FlipRecord;
import com.geterminal.model.GeTax;
import com.geterminal.model.OpenLot;
import com.geterminal.model.PriceSeries;
import com.geterminal.model.SlotSnapshot;
import com.geterminal.model.WikiItemQuote;
import com.geterminal.net.LocalBridgeServer;
import com.geterminal.net.WikiPriceClient;
import com.geterminal.ui.chart.ChartDataAdapter;
import com.geterminal.ui.chart.MarginSparkline;
import com.geterminal.ui.chart.PriceChartRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import javax.swing.SwingWorker;
import javax.swing.filechooser.FileNameExtensionFilter;
import net.runelite.client.ui.PluginPanel;

/**
 * Multi-RSN RuneLite sidebar panel with LOG, FLIPS, WATCH, and RADAR views.
 */
public class GeTerminalPanel extends PluginPanel {
    private static final long MAX_IMPORT_FILE_BYTES = 25L * 1024L * 1024L;

    private final GeTerminalPlugin plugin;
    private final GeTerminalConfig config;
    private final FlipLogEngine flipLogEngine;
    private final WikiPriceClient wikiPriceClient;

    private final JComboBox<String> rsnSelector;
    private final JButton importBtn;
    private final JLabel statusLabel;
    private final JPanel listContainer;
    private final JTextField watchSearchField;
    private final JPanel watchSearchRow;
    private final JPanel chartContainer;
    private final JComponent chartCanvas;

    private final Map<String, JButton> tabButtons = new LinkedHashMap<>();
    private String activeTab = "LOG";
    private String selectedRsn = "";
    private String lastLoggedInRsn = "";
    private boolean updatingCombo = false;
    private int inspectedItemId = -1;
    private int chartHoverX = -1;

    public GeTerminalPanel(
            GeTerminalPlugin plugin,
            GeTerminalConfig config,
            FlipLogEngine flipLogEngine,
            WikiPriceClient wikiPriceClient) {
        super(false);
        this.plugin = plugin;
        this.config = config;
        this.flipLogEngine = flipLogEngine;
        this.wikiPriceClient = wikiPriceClient;

        setLayout(new BorderLayout(0, 6));
        setBackground(Palette.CANVAS_BG);
        setBorder(BorderFactory.createEmptyBorder(6, 6, 6, 6));

        // Header block: Title + Multi-RSN Switcher + Tabs
        JPanel header = new JPanel();
        header.setLayout(new BoxLayout(header, BoxLayout.Y_AXIS));
        header.setBackground(Palette.PANEL_SURFACE);
        header.setBorder(BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1));

        JPanel titleBar = new JPanel(new BorderLayout(4, 0));
        titleBar.setBackground(Palette.TITLE_STRIP);
        titleBar.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, Palette.HAIRLINE_BORDER),
                BorderFactory.createEmptyBorder(5, 8, 5, 8)));

        JLabel title = new JLabel("GE TERMINAL");
        title.setFont(TerminalKit.FONT_TITLE);
        title.setForeground(Palette.AMBER_PRIMARY);

        JPanel titleActions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 4, 0));
        titleActions.setOpaque(false);

        importBtn = styleMiniBtn("IMPORT", false);
        importBtn.setToolTipText("Import Flipping Utilities .json history into active RSN");
        importBtn.addActionListener(e -> handleImportJson());
        titleActions.add(importBtn);

        JButton refreshBtn = styleMiniBtn("SYNC", false);
        refreshBtn.addActionListener(e -> {
            wikiPriceClient.refreshAllAsync(this::refresh);
            refresh();
        });
        titleActions.add(refreshBtn);

        titleBar.add(title, BorderLayout.WEST);
        titleBar.add(titleActions, BorderLayout.EAST);
        header.add(titleBar);

        JPanel rsnRow = new JPanel(new BorderLayout(6, 0));
        rsnRow.setOpaque(false);
        rsnRow.setBorder(BorderFactory.createEmptyBorder(6, 8, 4, 8));
        JLabel rsnLbl = new JLabel("RSN");
        rsnLbl.setFont(TerminalKit.FONT_MICRO);
        rsnLbl.setForeground(Palette.MUTED_LABEL);

        rsnSelector = new JComboBox<>();
        rsnSelector.setFont(TerminalKit.FONT_BODY);
        rsnSelector.setBackground(Palette.CANVAS_BG);
        rsnSelector.setForeground(Palette.AMBER_HIGHLIGHT);
        rsnSelector.addActionListener(e -> {
            if (!updatingCombo && rsnSelector.getSelectedItem() != null) {
                selectedRsn = String.valueOf(rsnSelector.getSelectedItem());
                rebuildList();
            }
        });
        rsnRow.add(rsnLbl, BorderLayout.WEST);
        rsnRow.add(rsnSelector, BorderLayout.CENTER);
        header.add(rsnRow);

        JPanel tabGrid = new JPanel(new GridLayout(1, 4, 4, 0));
        tabGrid.setOpaque(false);
        tabGrid.setBorder(BorderFactory.createEmptyBorder(2, 8, 6, 8));
        for (String tab : new String[]{"LOG", "FLIPS", "WATCH", "RADAR"}) {
            JButton btn = styleMiniBtn(tab, tab.equals(activeTab));
            btn.addActionListener(e -> {
                activeTab = tab;
                updateTabStyles();
                rebuildList();
            });
            tabButtons.put(tab, btn);
            tabGrid.add(btn);
        }
        header.add(tabGrid);

        // Quick Watchlist add row (visible only on WATCH tab)
        watchSearchRow = new JPanel(new BorderLayout(4, 0));
        watchSearchRow.setOpaque(false);
        watchSearchRow.setBorder(BorderFactory.createEmptyBorder(0, 8, 6, 8));
        watchSearchField = new JTextField();
        watchSearchField.setFont(TerminalKit.FONT_BODY);
        watchSearchField.setBackground(Palette.CANVAS_BG);
        watchSearchField.setForeground(Palette.AMBER_HIGHLIGHT);
        watchSearchField.setCaretColor(Palette.AMBER_HIGHLIGHT);
        watchSearchField.setToolTipText("Add item name or ID to Watchlist");
        watchSearchField.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1),
                BorderFactory.createEmptyBorder(3, 6, 3, 6)));
        JButton addWatchBtn = styleMiniBtn("+WATCH", true);
        addWatchBtn.addActionListener(e -> handleAddWatch());
        watchSearchField.addActionListener(e -> handleAddWatch());
        watchSearchRow.add(watchSearchField, BorderLayout.CENTER);
        watchSearchRow.add(addWatchBtn, BorderLayout.EAST);
        watchSearchRow.setVisible(false);
        header.add(watchSearchRow);

        statusLabel = new JLabel("Local-first FIFO ready");
        statusLabel.setFont(TerminalKit.FONT_MICRO);
        statusLabel.setForeground(Palette.MUTED_LABEL);
        statusLabel.setBorder(BorderFactory.createEmptyBorder(0, 8, 6, 8));
        header.add(statusLabel);

        chartContainer = new JPanel(new BorderLayout(0, 2));
        chartContainer.setBackground(Palette.CANVAS_BG);
        chartContainer.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, Palette.HAIRLINE_BORDER),
                BorderFactory.createEmptyBorder(4, 6, 6, 6)));
        chartCanvas = new JComponent() {
            @Override
            protected void paintComponent(Graphics g) {
                paintInspectedChart((Graphics2D) g, getWidth(), getHeight());
            }
        };
        chartCanvas.setPreferredSize(new Dimension(210, 148));
        MouseAdapter hoverListener = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent e) {
                chartHoverX = e.getX();
                chartCanvas.repaint();
            }

            @Override
            public void mouseExited(MouseEvent e) {
                chartHoverX = -1;
                chartCanvas.repaint();
            }
        };
        chartCanvas.addMouseMotionListener(hoverListener);
        chartCanvas.addMouseListener(hoverListener);
        chartContainer.add(chartCanvas, BorderLayout.CENTER);
        chartContainer.setVisible(false);
        header.add(chartContainer);

        add(header, BorderLayout.NORTH);

        listContainer = new JPanel();
        listContainer.setLayout(new BoxLayout(listContainer, BoxLayout.Y_AXIS));
        listContainer.setBackground(Palette.CANVAS_BG);

        JScrollPane scroll = new JScrollPane(listContainer);
        scroll.setBackground(Palette.CANVAS_BG);
        scroll.getViewport().setBackground(Palette.CANVAS_BG);
        scroll.setBorder(BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1));
        scroll.getVerticalScrollBar().setUnitIncrement(16);
        add(scroll, BorderLayout.CENTER);
    }

    public void refresh() {
        SwingUtilities.invokeLater(() -> {
            syncRsnDropdown();
            rebuildList();
        });
    }

    private void syncRsnDropdown() {
        updatingCombo = true;
        try {
            List<String> known = flipLogEngine.listKnownRsns();
            String loggedIn = plugin.getActiveRsn();
            if (loggedIn != null && !loggedIn.isEmpty() && !known.contains(loggedIn)) {
                known.add(0, loggedIn);
            }
            if (loggedIn != null && !loggedIn.isEmpty() && !loggedIn.equals(lastLoggedInRsn)) {
                selectedRsn = loggedIn;
                lastLoggedInRsn = loggedIn;
            } else if ((selectedRsn == null || selectedRsn.isEmpty()) && !known.isEmpty()) {
                selectedRsn = loggedIn != null && !loggedIn.isEmpty() ? loggedIn : known.get(0);
            }
            rsnSelector.removeAllItems();
            for (String rsn : known) {
                rsnSelector.addItem(rsn);
            }
            if (selectedRsn != null && !selectedRsn.isEmpty()) {
                rsnSelector.setSelectedItem(selectedRsn);
            }
        } finally {
            updatingCombo = false;
        }
    }

    private void updateTabStyles() {
        for (Map.Entry<String, JButton> entry : tabButtons.entrySet()) {
            boolean active = entry.getKey().equals(activeTab);
            entry.getValue().setBackground(active ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
            entry.getValue().setForeground(active ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
        }
        watchSearchRow.setVisible("WATCH".equals(activeTab));
    }

    private void handleImportJson() {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Import Flipping Utilities JSON");
        chooser.setFileFilter(new FileNameExtensionFilter("JSON Files (*.json)", "json"));
        int choice = chooser.showOpenDialog(this);
        if (choice != JFileChooser.APPROVE_OPTION) {
            return;
        }
        File file = chooser.getSelectedFile();
        if (file == null || !file.isFile()) {
            return;
        }
        if (file.length() > MAX_IMPORT_FILE_BYTES) {
            statusLabel.setText("Import rejected: file exceeds 25 MB limit");
            return;
        }
        String resolvedRsn = selectedRsn != null && !selectedRsn.isEmpty()
                ? selectedRsn
                : (plugin.getActiveRsn() != null ? plugin.getActiveRsn() : "");
        if (resolvedRsn.isEmpty()) {
            String name = file.getName();
            int dot = name.lastIndexOf('.');
            resolvedRsn = (dot > 0 ? name.substring(0, dot) : name).trim();
            if (resolvedRsn.isEmpty()) {
                statusLabel.setText("Import failed: could not determine RSN");
                return;
            }
            selectedRsn = resolvedRsn;
        }
        final String targetRsn = resolvedRsn;
        final int retentionDays = config.historyRetentionDays();
        final int maxFlips = config.maxRecordedFlips();

        importBtn.setEnabled(false);
        statusLabel.setText("Importing " + file.getName() + "...");

        new SwingWorker<Integer, Void>() {
            @Override
            protected Integer doInBackground() throws IOException {
                String content = Files.readString(file.toPath(), StandardCharsets.UTF_8);
                int imported = flipLogEngine.importFlippingUtilitiesJson(targetRsn, content);
                flipLogEngine.applyRetention(
                        targetRsn,
                        retentionDays,
                        maxFlips,
                        System.currentTimeMillis());
                return imported;
            }

            @Override
            protected void done() {
                importBtn.setEnabled(true);
                try {
                    int imported = get();
                    statusLabel.setText("Imported " + imported + " trades for " + targetRsn);
                    refresh();
                } catch (Exception ex) {
                    Throwable cause = ex.getCause() != null ? ex.getCause() : ex;
                    statusLabel.setText("Import failed: " + cause.getMessage());
                }
            }
        }.execute();
    }

    private void handleAddWatch() {
        if (selectedRsn == null || selectedRsn.isEmpty()) {
            return;
        }
        String raw = watchSearchField.getText().trim();
        if (raw.isEmpty()) {
            return;
        }
        int itemId = -1;
        try {
            itemId = Integer.parseInt(raw);
        } catch (NumberFormatException ignored) {
            List<WikiItemQuote> matches = wikiPriceClient.findQuotesByName(raw, 1);
            if (!matches.isEmpty()) {
                itemId = matches.get(0).id;
            }
        }
        if (itemId > 0) {
            flipLogEngine.toggleWatchlist(selectedRsn, itemId);
            watchSearchField.setText("");
            rebuildList();
        } else {
            statusLabel.setText("Item not found in Wiki catalog: " + raw);
        }
    }

    private void rebuildList() {
        listContainer.removeAll();
        renderQueuedFromWebSection();
        String rsn = selectedRsn != null ? selectedRsn : "";

        if (rsn.isEmpty()) {
            statusLabel.setText("Log into RuneLite or open a saved RSN ledger");
            addEmptyMessage("Waiting for RuneLite character...");
        } else if ("LOG".equals(activeTab)) {
            renderLogTab(rsn);
        } else if ("FLIPS".equals(activeTab)) {
            renderFlipsTab(rsn);
        } else if ("WATCH".equals(activeTab)) {
            renderWatchTab(rsn);
        } else {
            renderRadarTab(rsn);
        }

        listContainer.revalidate();
        listContainer.repaint();
        chartContainer.setVisible(inspectedItemId > 0);
        if (inspectedItemId > 0) {
            chartCanvas.repaint();
        }
    }

    private void renderQueuedFromWebSection() {
        List<LocalBridgeServer.QueuedFlip> queued = plugin.getQueuedFlips();
        if (queued == null || queued.isEmpty()) {
            return;
        }
        JPanel sectionRow = new JPanel(new BorderLayout(4, 0));
        sectionRow.setOpaque(false);
        sectionRow.setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 4));
        sectionRow.setMaximumSize(new Dimension(Integer.MAX_VALUE, 24));

        JLabel hdr = new JLabel("QUEUED FROM WEB (" + queued.size() + ")");
        hdr.setFont(TerminalKit.FONT_MICRO);
        hdr.setForeground(Palette.AMBER_HIGHLIGHT);
        sectionRow.add(hdr, BorderLayout.WEST);

        JButton clearBtn = styleMiniBtn("CLEAR", false);
        clearBtn.setForeground(Palette.LOSS_RED);
        clearBtn.setToolTipText("Clear all queued web flip intents");
        clearBtn.addActionListener(e -> {
            plugin.clearQueuedFlips();
            rebuildList();
        });
        sectionRow.add(clearBtn, BorderLayout.EAST);
        listContainer.add(sectionRow);

        for (int i = 0; i < queued.size(); i++) {
            final LocalBridgeServer.QueuedFlip q = queued.get(i);
            JPanel card = makeRowCard(i % 2 == 0);
            card.setBorder(BorderFactory.createCompoundBorder(
                    BorderFactory.createLineBorder(Palette.AMBER_PRIMARY, 1),
                    BorderFactory.createEmptyBorder(5, 7, 5, 7)));

            String sideLabel = "sell".equalsIgnoreCase(q.side) ? "SELL" : "BUY";
            String title = q.itemName != null && !q.itemName.isEmpty() ? q.itemName : ("Item #" + q.itemId);
            String sub = String.format("%s x%,d · B %s / S %s",
                    sideLabel,
                    q.quantity,
                    TerminalKit.formatGp(q.buyPrice),
                    TerminalKit.formatGp(q.sellPrice));
            Color sideCol = "sell".equalsIgnoreCase(q.side) ? Palette.PROFIT_GREEN : Palette.AMBER_HIGHLIGHT;

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 3, 0));
            actions.setOpaque(false);

            long targetPrice = "sell".equalsIgnoreCase(q.side) ? q.sellPrice : q.buyPrice;
            if (config.enableClickToFill() && targetPrice > 0L) {
                JButton fillBtn = styleMiniBtn("FILL", true);
                fillBtn.setToolTipText("Prefill open GE price input box (never submits)");
                fillBtn.addActionListener(e -> plugin.fillOpenGeInput(targetPrice, GeTerminalPlugin.InputFillMode.PRICE));
                actions.add(fillBtn);
            }

            JButton dismissBtn = styleMiniBtn("X", false);
            dismissBtn.setForeground(Palette.LOSS_RED);
            dismissBtn.setToolTipText("Dismiss queued flip");
            dismissBtn.addActionListener(e -> {
                plugin.dismissQueuedFlip(q.itemId);
                rebuildList();
            });
            actions.add(dismissBtn);

            populateCard(card, title, sub, sideLabel, sideCol, actions);
            card.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    inspectItem(q.itemId);
                }
            });
            listContainer.add(card);
            listContainer.add(Box.createVerticalStrut(4));
        }
        listContainer.add(Box.createVerticalStrut(4));
    }

    private void inspectItem(int itemId) {
        if (itemId <= 0) {
            return;
        }
        inspectedItemId = itemId;
        chartHoverX = -1;
        chartContainer.setVisible(true);
        wikiPriceClient.fetchTimeseriesAsync(itemId, "5m", this::refresh);
        chartCanvas.repaint();
    }

    private void paintInspectedChart(Graphics2D g, int w, int h) {
        if (inspectedItemId <= 0 || w <= 20 || h <= 40) {
            return;
        }
        WikiItemQuote quote = wikiPriceClient.getQuote(inspectedItemId);
        PriceSeries series = wikiPriceClient.getSeries(inspectedItemId, "5m");
        ChartDataAdapter.ChartSeries cs = ChartDataAdapter.from(series, quote);

        long buyPrice = quote != null ? quote.instantBuy : 0L;
        long sellPrice = quote != null ? quote.instantSell : 0L;
        PriceChartRenderer.Options opts = PriceChartRenderer.Options.full();
        opts.activeBuyPrice = buyPrice;
        opts.activeSellPrice = sellPrice;
        opts.breakEvenPrice = buyPrice > 0L ? GeTax.breakEvenSellPrice(inspectedItemId, buyPrice) : 0L;
        opts.hoverX = chartHoverX;

        int sparkH = 26;
        int mainH = Math.max(60, h - sparkH - 2);
        PriceChartRenderer.render(g, new Rectangle(0, 0, w, mainH), cs, opts);
        MarginSparkline.render(g, new Rectangle(0, mainH + 2, w, sparkH), cs);
    }

    private void renderLogTab(String rsn) {
        List<FlipRecord> flips = flipLogEngine.getFlips(rsn);
        long totalPnl = flipLogEngine.getWeeklyPnl(rsn, System.currentTimeMillis());
        double winRate = flipLogEngine.getWinRatePctExclMc(rsn);
        statusLabel.setText(String.format("7d %s | Win %.1f%% (ex-MC)", TerminalKit.formatSignedGp(totalPnl), winRate));

        if (flips.isEmpty()) {
            addEmptyMessage("No completed FIFO flips for " + rsn + " yet.");
            return;
        }
        int shown = Math.min(40, flips.size());
        for (int i = 0; i < shown; i++) {
            final FlipRecord f = flips.get(i);
            JPanel card = makeRowCard(i % 2 == 0);
            String title = f.itemName;
            String sub = String.format("x%,d  %s -> %s",
                    f.quantity, TerminalKit.formatGp(f.buyUnitPrice), TerminalKit.formatGp(f.sellUnitPrice));
            String right = TerminalKit.formatSignedGp(f.netProfit);
            Color rightCol = f.netProfit >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED;

            JButton mcBtn = styleMiniBtn(f.marginCheck ? "MC" : "FLIP", f.marginCheck);
            mcBtn.setForeground(f.marginCheck ? Palette.LOSS_RED : Palette.AMBER_PRIMARY);
            mcBtn.setToolTipText("Toggle margin-check exclusion from win rate");
            mcBtn.addActionListener(e -> {
                flipLogEngine.toggleMarginCheck(rsn, f.id);
                rebuildList();
            });

            populateCard(card, title, sub, right, rightCol, mcBtn);
            listContainer.add(card);
            listContainer.add(Box.createVerticalStrut(4));
        }
    }

    private void renderFlipsTab(String rsn) {
        long nowMs = System.currentTimeMillis();
        SlotSnapshot[] slots = flipLogEngine.getSlots(rsn);
        List<SlotSnapshot> activeSlots = new java.util.ArrayList<>();
        int staleCount = 0;
        for (SlotSnapshot s : slots) {
            if (s != null && !s.isEmpty() && !s.isTerminal()) {
                activeSlots.add(s);
                if (flipLogEngine.isSlotStale(rsn, s, nowMs)) {
                    staleCount++;
                }
            }
        }

        List<OpenLot> lots = flipLogEngine.getOpenLots(rsn);
        List<FlipRecord> flips = flipLogEngine.getFlips(rsn);
        String staleSuffix = staleCount > 0 ? (" | STALE: " + staleCount) : "";
        statusLabel.setText("Active: " + activeSlots.size() + " | Lots: " + lots.size() + staleSuffix);

        if (activeSlots.isEmpty() && lots.isEmpty() && flips.isEmpty()) {
            addEmptyMessage("No active GE slots, open lots, or flips for " + rsn + ".");
            return;
        }

        if (!activeSlots.isEmpty()) {
            addSectionLabel("ACTIVE GE SLOTS (" + activeSlots.size() + ")"
                    + (staleCount > 0 ? " — " + staleCount + " STALE" : ""));
            for (int i = 0; i < activeSlots.size(); i++) {
                SlotSnapshot s = activeSlots.get(i);
                boolean stale = flipLogEngine.isSlotStale(rsn, s, nowMs);
                long elapsedMin = s.openedAtMs > 0L ? Math.max(0L, (nowMs - s.openedAtMs) / 60_000L) : 0L;
                long medianMin = Math.max(1L, flipLogEngine.getMedianFillDurationMs(rsn, s.itemId) / 60_000L);
                long thresholdMin = Math.round(medianMin * FlipLogEngine.STALE_FILL_MULTIPLIER);

                JPanel card = makeRowCard(i % 2 == 0);
                if (stale) {
                    card.setBorder(BorderFactory.createCompoundBorder(
                            BorderFactory.createLineBorder(Palette.LOSS_RED, 1),
                            BorderFactory.createEmptyBorder(5, 7, 5, 7)));
                }
                String side = s.isBuy() ? "BUY" : "SELL";
                String sub = String.format("S%d %s %,d/%,d @ %s · %dm (1.5x=%dm)",
                        s.slot + 1, side, s.filledQty, s.totalQty,
                        TerminalKit.formatGp(s.price), elapsedMin, thresholdMin);
                String right = stale ? "STALE · REPRICE" : side;
                Color rightCol = stale ? Palette.LOSS_RED : Palette.AMBER_PRIMARY;
                populateCard(card, s.itemName, sub, right, rightCol, null);
                listContainer.add(card);
                listContainer.add(Box.createVerticalStrut(4));
            }
        }

        if (!lots.isEmpty()) {
            addSectionLabel("HELD OPEN BUY LOTS (" + lots.size() + ")");
            for (int i = 0; i < lots.size(); i++) {
                OpenLot lot = lots.get(i);
                JPanel card = makeRowCard(i % 2 == 0);
                WikiItemQuote quote = wikiPriceClient.getQuote(lot.itemId);
                long estExit = 0L;
                boolean hasEst = quote != null && quote.instantSell > 0L;
                if (hasEst) {
                    try {
                        estExit = GeTax.netFlipProfit(lot.itemId, lot.unitPrice, quote.instantSell, lot.remainingQty);
                    } catch (ArithmeticException overflow) {
                        hasEst = false;
                    }
                }
                populateCard(
                        card,
                        lot.itemName,
                        String.format("Held x%,d @ %s", lot.remainingQty, TerminalKit.formatGp(lot.unitPrice)),
                        hasEst ? "Est " + TerminalKit.formatSignedGp(estExit) : "OPEN",
                        estExit >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED,
                        null);
                listContainer.add(card);
                listContainer.add(Box.createVerticalStrut(4));
            }
        }

        if (!flips.isEmpty()) {
            Map<Integer, long[]> byItem = new LinkedHashMap<>();
            Map<Integer, String> names = new LinkedHashMap<>();
            for (FlipRecord f : flips) {
                long[] agg = byItem.computeIfAbsent(f.itemId, k -> new long[3]);
                agg[0] += 1L;
                agg[1] += f.quantity;
                try {
                    agg[2] = Math.addExact(agg[2], f.netProfit);
                } catch (ArithmeticException overflow) {
                    agg[2] = f.netProfit >= 0L ? Long.MAX_VALUE : Long.MIN_VALUE;
                }
                names.putIfAbsent(f.itemId, f.itemName);
            }
            addSectionLabel("REALIZED BY ITEM (" + byItem.size() + ")");
            int idx = 0;
            for (Map.Entry<Integer, long[]> entry : byItem.entrySet()) {
                long[] agg = entry.getValue();
                JPanel card = makeRowCard(idx++ % 2 == 0);
                populateCard(
                        card,
                        names.getOrDefault(entry.getKey(), "Item #" + entry.getKey()),
                        String.format("%d flips · %,d qty", agg[0], agg[1]),
                        TerminalKit.formatSignedGp(agg[2]),
                        agg[2] >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED,
                        null);
                listContainer.add(card);
                listContainer.add(Box.createVerticalStrut(4));
            }
        }
    }

    private void renderWatchTab(String rsn) {
        List<Integer> watchIds = flipLogEngine.getWatchlist(rsn);
        statusLabel.setText("Watchlist: " + watchIds.size() + " items");
        if (watchIds.isEmpty()) {
            addEmptyMessage("Empty watchlist. Enter an item name/ID above and click +WATCH.");
            return;
        }
        for (int i = 0; i < watchIds.size(); i++) {
            final int id = watchIds.get(i);
            final WikiItemQuote q = wikiPriceClient.getQuote(id);
            JPanel card = makeRowCard(i % 2 == 0);
            String title = q != null ? q.name : ("Item #" + id);
            String sub = q != null
                    ? String.format("B %s / S %s · 1h %s",
                            TerminalKit.formatGp(q.instantBuy),
                            TerminalKit.formatGp(q.instantSell),
                            TerminalKit.formatGp(q.vol1h()))
                    : "Waiting for Wiki quote...";
            long margin = q != null ? q.netMargin() : 0L;
            String right = q != null ? TerminalKit.formatSignedGp(margin) : "--";
            Color rightCol = margin >= 0L ? Palette.PROFIT_GREEN : Palette.LOSS_RED;

            JButton delBtn = styleMiniBtn("X", false);
            delBtn.setForeground(Palette.LOSS_RED);
            delBtn.addActionListener(e -> {
                flipLogEngine.toggleWatchlist(rsn, id);
                rebuildList();
            });
            populateCard(card, title, sub, right, rightCol, delBtn);
            card.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    inspectItem(id);
                }
            });
            listContainer.add(card);
            listContainer.add(Box.createVerticalStrut(4));
        }
    }

    private void renderRadarTab(String rsn) {
        List<WikiItemQuote> candidates = wikiPriceClient.findRadarCandidates(
                config.minRadarVolume(),
                config.minRadarMargin(),
                config.maxCapitalPerSlot(),
                25);
        statusLabel.setText(String.format("MinVol %d | MinMargin %s",
                config.minRadarVolume(), TerminalKit.formatGp(config.minRadarMargin())));

        if (candidates.isEmpty()) {
            addEmptyMessage("No items match Radar filters (or Wiki feed still loading).");
            return;
        }

        for (int i = 0; i < candidates.size(); i++) {
            final WikiItemQuote q = candidates.get(i);
            JPanel card = makeRowCard(i % 2 == 0);
            String sub = String.format("B %s / S %s · 1h %s · %.2f%%",
                    TerminalKit.formatGp(q.instantBuy),
                    TerminalKit.formatGp(q.instantSell),
                    TerminalKit.formatGp(q.vol1h()),
                    q.roiPct());
            String right = TerminalKit.formatSignedGp(q.netMargin());

            JPanel actions = new JPanel(new FlowLayout(FlowLayout.RIGHT, 3, 0));
            actions.setOpaque(false);
            JButton watchBtn = styleMiniBtn("+W", false);
            watchBtn.addActionListener(e -> {
                flipLogEngine.toggleWatchlist(rsn, q.id);
                rebuildList();
            });
            actions.add(watchBtn);

            if (config.enableClickToFill() && q.instantBuy > 0L) {
                JButton fillBtn = styleMiniBtn("FILL", true);
                fillBtn.setToolTipText("Prefill open GE price input box (never submits)");
                fillBtn.addActionListener(e -> plugin.fillOpenGeInput(q.instantBuy, GeTerminalPlugin.InputFillMode.PRICE));
                actions.add(fillBtn);
            }

            populateCard(card, q.name, sub, right, Palette.PROFIT_GREEN, actions);
            card.addMouseListener(new MouseAdapter() {
                @Override
                public void mouseClicked(MouseEvent e) {
                    inspectItem(q.id);
                }
            });
            listContainer.add(card);
            listContainer.add(Box.createVerticalStrut(4));
        }
    }

    private JPanel makeRowCard(boolean even) {
        JPanel card = new JPanel(new BorderLayout(4, 2));
        card.setBackground(even ? Palette.PANEL_SURFACE : Palette.ROW_ALT);
        card.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.GRIDLINE, 1),
                BorderFactory.createEmptyBorder(5, 7, 5, 7)));
        card.setMaximumSize(new Dimension(Integer.MAX_VALUE, 52));
        return card;
    }

    private void populateCard(
            JPanel card, String title, String sub, String rightText, Color rightCol, java.awt.Component action) {
        JPanel left = new JPanel();
        left.setLayout(new BoxLayout(left, BoxLayout.Y_AXIS));
        left.setOpaque(false);
        left.setMinimumSize(new Dimension(0, 0));
        JLabel tLbl = new JLabel(title);
        tLbl.putClientProperty("html.disable", Boolean.TRUE);
        tLbl.setFont(TerminalKit.FONT_HEADER);
        tLbl.setForeground(Palette.AMBER_HIGHLIGHT);
        tLbl.setToolTipText(title);
        JLabel sLbl = new JLabel(sub);
        sLbl.putClientProperty("html.disable", Boolean.TRUE);
        sLbl.setFont(TerminalKit.FONT_MICRO);
        sLbl.setForeground(Palette.MUTED_LABEL);
        sLbl.setToolTipText(sub);
        left.add(tLbl);
        left.add(sLbl);

        JPanel right = new JPanel();
        right.setLayout(new BoxLayout(right, BoxLayout.Y_AXIS));
        right.setOpaque(false);
        JLabel rLbl = new JLabel(rightText);
        rLbl.putClientProperty("html.disable", Boolean.TRUE);
        rLbl.setFont(TerminalKit.FONT_BODY);
        rLbl.setForeground(rightCol);
        rLbl.setAlignmentX(RIGHT_ALIGNMENT);
        right.add(rLbl);
        if (action != null) {
            right.add(Box.createVerticalStrut(2));
            right.add(action);
        }

        card.add(left, BorderLayout.CENTER);
        card.add(right, BorderLayout.EAST);
    }

    private void addSectionLabel(String text) {
        JLabel lbl = new JLabel(text);
        lbl.setFont(TerminalKit.FONT_MICRO);
        lbl.setForeground(Palette.AMBER_PRIMARY);
        lbl.setBorder(BorderFactory.createEmptyBorder(4, 4, 4, 4));
        listContainer.add(lbl);
    }

    private void addEmptyMessage(String text) {
        JLabel lbl = new JLabel(text);
        lbl.setFont(TerminalKit.FONT_BODY);
        lbl.setForeground(Palette.MUTED_LABEL);
        lbl.setBorder(BorderFactory.createEmptyBorder(14, 8, 14, 8));
        listContainer.add(lbl);
    }

    private JButton styleMiniBtn(String text, boolean active) {
        JButton btn = new JButton(text);
        btn.setFont(TerminalKit.FONT_MICRO);
        btn.setFocusPainted(false);
        btn.setBackground(active ? Palette.CHIP_AMBER_BG : Palette.CANVAS_BG);
        btn.setForeground(active ? Palette.AMBER_HIGHLIGHT : Palette.MUTED_LABEL);
        btn.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createLineBorder(Palette.HAIRLINE_BORDER, 1),
                BorderFactory.createEmptyBorder(2, 5, 2, 5)));
        return btn;
    }
}
