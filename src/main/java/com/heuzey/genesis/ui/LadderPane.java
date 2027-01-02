package com.heuzey.genesis.ui;

import com.heuzey.genesis.blotter.DayResult;
import com.heuzey.genesis.blotter.DayResults;
import com.heuzey.genesis.chart.DayTrades;
import com.heuzey.genesis.chart.Drawings;
import com.heuzey.genesis.chart.KeyLevels;
import com.heuzey.genesis.chart.StockDay;
import com.heuzey.genesis.facts.StockFacts;
import com.heuzey.genesis.feed.AccountDay;
import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthFeed;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.MarketHours;
import com.heuzey.genesis.feed.MarketState;
import com.heuzey.genesis.feed.PriceHistory;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.SymbolContext;
import com.heuzey.genesis.feed.TradeFeed;
import com.heuzey.genesis.ladder.Depth;
import com.heuzey.genesis.ladder.HaltWatch;
import com.heuzey.genesis.ladder.LadderGrid;
import com.heuzey.genesis.orders.Decision;
import com.heuzey.genesis.orders.Hours;
import com.heuzey.genesis.orders.Intent;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRequest;
import com.heuzey.genesis.orders.Session;
import javafx.scene.control.Button;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/** The price ladder for the active symbol, and the controls that go with it. */
public final class LadderPane extends BorderPane {

    private static final long FLASH = 450_000_000L;
    /** How often the volume at each price is added up again. */
    private static final long VOLUME_EVERY = 250_000_000L;

    /** What the mouse button went down on. */
    private sealed interface Press {
    }

    private record CellPress(Side side, int row, long price, boolean control, Decision shown) implements Press {
    }

    private record ClosePress(Side side, int row, List<Order> orders) implements Press {
    }

    private record DragPress(Order order, int row) implements Press {
    }

    private final DepthFeed feed;
    /** Only for what it says about halts. */
    private final TradeFeed trades;
    /** For the price levels, which the user draws on the charts. */
    private final Drawings drawings;
    private final PriceHistory history;
    /** Of the account that this ladder trades. */
    private DayResults day;
    /** The prices and the trades of the day. */
    private final StockDay stock;
    private final TitleBar titleBar;
    private final OrderBar orderBar = new OrderBar(() -> dirty = true, this::offsetChosen, this::hoursChosen);
    private final QuickBar quickBar = new QuickBar(this::trade, () -> dirty = true);
    private final OrderTicket ticket;
    private final MessageBar messageBar;
    private final HaltBar haltBar = new HaltBar();
    /** Null without any facts. */
    private final FactsBar factsBar;
    private final HaltWatch haltWatch = new HaltWatch();
    private final PositionStrip positionStrip = new PositionStrip();
    private final LadderCanvas canvas = new LadderCanvas();
    private final LadderGrid grid = new LadderGrid();
    private final Depth depth = new Depth();
    private final LatencyWindow drawTimes = new LatencyWindow(1_000);

    private Runnable onHint = () -> {
    };
    private Runnable onNearHalt = () -> {
    };
    private String symbol;
    private MarketState market;
    private long drawnMarket = -1;
    private long drawnOrders = -1;
    private long drawnDrawings = -1;
    /** When the depth was last put together, in nanoseconds. */
    private long drawnDepth = System.nanoTime();
    /** Whether Schwab's depth has stopped. Old depth looks just like live depth, so it is not shown then. */
    private boolean silent;
    private LadderCanvas.Levels levels;
    private KeyLevels drawnLevels;
    private List<KeyLevels.Level> pivots = List.of();
    private long drawnVolume = -1;
    private long nextVolume;
    private Session session;
    /** When the parts around the ladder are due again. */
    private long nextRefresh;
    private double wheel;
    private boolean dirty = true;

    private int hoverRow = -1;
    private double hoverX = -1;
    private boolean control;
    private Press press;
    private int flashRow = -1;
    private long flashUntil;
    private long glowUntil;

    /**
     * @param history for what shares from the day before made today, or null if there is none
     * @param stock   of the same symbol. Its owner loads it
     * @param facts   null for none
     * @param browser opens a filing
     */
    public LadderPane(SymbolContext context, DepthFeed feed, TradeFeed trades, PriceHistory history, Drawings drawings, OrderManager orders, StockDay stock,
                      StockFacts facts, Consumer<URI> browser) {
        this.stock = stock;
        titleBar = new TitleBar(this::zoom, this::center, trades.info().hasEveryTrade() ? this::showVolume : null);
        this.feed = feed;
        this.trades = trades;
        market = new MarketState(trades.info().hasEveryExchange());
        this.drawings = drawings;
        this.history = history;
        day = new DayResults(orders.feed(), history);
        ticket = new OrderTicket(orders, orderBar::autoSend, this::refresh);
        messageBar = new MessageBar(ticket);
        VBox top = new VBox(titleBar.view());
        factsBar = facts == null ? null : new FactsBar(facts, browser);
        if (factsBar != null) {
            top.getChildren().add(factsBar.view());
        }
        if (orders.canTrade()) {
            top.getChildren().addAll(orderBar.view(), quickBar.view(), actionBar(), messageBar.view());
        }
        top.getChildren().add(haltBar.view());
        setTop(top);
        setCenter(canvas);
        setBottom(positionStrip.view());
        titleBar.mode(orders, false);
        titleBar.zoom(grid);
        mouse();
        if (orders.canTrade()) {
            orderMouse();
        }
        context.onChange(this::load);
    }

    private FlowBar actionBar() {
        Button flatten = new Button("Flatten");
        Button reverse = new Button("Reverse");
        Button cancelBuys = new Button("Cancel buys");
        Button cancelAll = new Button("Cancel all");
        Button cancelSells = new Button("Cancel sells");
        Look.small(flatten, reverse, cancelBuys, cancelAll, cancelSells);
        flatten.setTooltip(new Tooltip("Cancel all orders, then close the position"));
        reverse.setTooltip(new Tooltip("Flatten, then open the same size on the other side"));
        flatten.setOnAction(e -> ticket.flatten());
        reverse.setOnAction(e -> ticket.reverse());
        cancelBuys.setOnAction(e -> orders().cancelAll(Side.BUY));
        cancelAll.setOnAction(e -> orders().cancelAll(null));
        cancelSells.setOnAction(e -> orders().cancelAll(Side.SELL));
        return new FlowBar(6, Look.ROW_PADDING).left(flatten, reverse).right(cancelBuys, cancelAll, cancelSells);
    }

    /** Whoever this ladder trades with now, simulated or real. */
    OrderManager orders() {
        return ticket.orders();
    }

    /** Draws everything again in the next frame. */
    private void refresh() {
        nextRefresh = 0;
        dirty = true;
    }

    /** Switches between simulated and real orders. Nothing half done carries over, and Auto Send goes off. */
    void trade(OrderManager next, boolean real) {
        orders().unload();
        orderBar.autoSendOff();
        press = null;
        drawnOrders = -1;
        ticket.use(next, real);
        day.close();
        day = new DayResults(next.feed(), history);
        titleBar.mode(next, real);
        if (symbol != null) {
            next.load(symbol, market);
        }
    }

    /** For a message from outside the ladder. */
    void hint(String text) {
        onHint.run();
        ticket.hint(text);
    }

    /** @param show makes the ladder visible, because nobody would read a message on one that a chart covers */
    void onHint(Runnable show) {
        onHint = show;
    }

    /** @param alarm runs when the stock gets close to a price at which it halts */
    void onNearHalt(Runnable alarm) {
        onNearHalt = alarm;
    }

    int step() {
        return grid.step();
    }

    long quantity() {
        return orderBar.quantity();
    }

    /** In cents. */
    long offset() {
        return orderBar.offset();
    }

    boolean showsVolume() {
        return canvas.showsVolume();
    }

    /** Needs a feed with every trade. */
    private void showVolume(boolean on) {
        canvas.showVolume(on && trades.info().hasEveryTrade());
        titleBar.volume(canvas.showsVolume());
        // The columns under the mouse are others now.
        press = null;
        dirty = true;
    }

    /** What this ladder's account did today, or null before the first answer. */
    AccountDay accountDay() {
        return day.day();
    }

    /** Puts back what the user had set. */
    void restore(int step, long quantity, long offset, boolean volume) {
        showVolume(volume);
        grid.step(step);
        titleBar.zoom(grid);
        orderBar.quantity(quantity);
        orderBar.offset(offset);
    }

    // Symbol and view

    /** @param newSymbol null to show nothing */
    private void load(String newSymbol) {
        symbol = newSymbol;
        drawnDrawings = -1;
        haltWatch.reset();
        // A fresh mailbox: anything still arriving for the old symbol lands in the old one and is ignored.
        MarketState old = market;
        market = new MarketState(trades.info().hasEveryExchange());
        grid.reset();
        press = null;
        ticket.forgetQuestion();
        if (newSymbol == null) {
            ticket.clearHint();
            orders().unload();
        } else {
            orders().load(newSymbol, market);
            feed.subscribe(newSymbol, market);
            trades.subscribe(newSymbol, market);
        }
        // The old one last, so loading the same symbol again keeps its subscription.
        feed.unsubscribe(old);
        trades.unsubscribe(old);
    }

    /** For when the window closes. */
    void close() {
        feed.unsubscribe(market);
        trades.unsubscribe(market);
        day.close();
        orders().close();
    }

    String busy() {
        return orders().busy();
    }

    private void zoom(int by) {
        grid.zoom(by);
        press = null;
        titleBar.zoom(grid);
        dirty = true;
    }

    /** The Center button. Unlike the automatic centering, it also resets the zoom. */
    private void center() {
        long price = marketPrice(market.top());
        if (price > 0) {
            press = null;
            grid.resetZoom();
            grid.center(price);
            titleBar.zoom(grid);
            dirty = true;
        }
    }

    /** The last trade. Before the first one, the middle of the quote, just to place the view. */
    private static long marketPrice(Top top) {
        if (top == null) {
            return 0;
        }
        return top.last() > 0 ? top.last() : top.bid() > 0 && top.ask() > 0 ? (top.bid() + top.ask()) / 2 : 0;
    }

    // Mouse

    private void mouse() {
        canvas.setOnScroll(e -> {
            wheel -= e.getDeltaY() / LadderCanvas.ROW;
            int rows = (int) wheel;
            wheel -= rows;
            if (rows != 0 && grid.placed()) {
                // The price under the mouse changes, so a click that began before this is off.
                press = null;
                grid.scroll(rows);
                dirty = true;
            }
        });
        canvas.setOnMouseMoved(this::track);
        canvas.setOnMouseDragged(this::track);
        canvas.setOnMouseExited(e -> {
            if (press == null) {
                hoverRow = -1;
                hoverX = -1;
                dirty = true;
            }
        });
    }

    private void orderMouse() {
        canvas.setOnMousePressed(e -> {
            track(e);
            press = isClick(e) ? pressed() : null;
            dirty = true;
        });
        canvas.setOnMouseReleased(e -> {
            track(e);
            Press p = press;
            press = null;
            dirty = true;
            if (p != null && isClick(e)) {
                released(p);
            }
        });
        // Holding or letting go of Control changes the preview even while the mouse stays still.
        sceneProperty().addListener((o, before, now) -> {
            if (now != null) {
                now.addEventFilter(KeyEvent.ANY, e -> {
                    if (e.getCode() == KeyCode.CONTROL) {
                        control = e.getEventType() == KeyEvent.KEY_PRESSED;
                        dirty = true;
                    } else if (e.getCode() == KeyCode.ESCAPE && e.getEventType() == KeyEvent.KEY_PRESSED) {
                        press = null;
                        ticket.answer(false);
                    }
                });
            }
        });
    }

    /** On a Mac, Control+click can be reported as the right button. A right click alone does nothing. */
    private static boolean isClick(MouseEvent e) {
        return e.getButton() == MouseButton.PRIMARY || e.getButton() == MouseButton.SECONDARY && e.isControlDown();
    }

    private void track(MouseEvent e) {
        int row = e.getX() < 0 || e.getX() >= canvas.getWidth() ? -1 : canvas.rowAt(e.getY());
        if (row != hoverRow || e.getX() != hoverX || control != e.isControlDown()) {
            hoverRow = row;
            hoverX = e.getX();
            control = e.isControlDown();
            dirty = true;
        }
    }

    private Press pressed() {
        if (!grid.placed() || hoverRow < 0) {
            return null;
        }
        Side column = canvas.orderColumn(hoverX);
        if (column != null) {
            List<Order> here = canvas.ordersAt(grid, orders().working(), column, hoverRow);
            if (here.isEmpty()) {
                return null;
            }
            if (canvas.onClose(hoverX)) {
                return new ClosePress(column, hoverRow, here);
            }
            if (here.size() > 1) {
                ticket.hint("Several orders share this row. Press x to cancel them all");
                return null;
            }
            return new DragPress(here.getFirst(), hoverRow);
        }
        Side side = canvas.sizeColumn(hoverX);
        if (side == null) {
            return null;
        }
        long price = grid.priceAt(hoverRow);
        return new CellPress(side, hoverRow, price, control, orders().decide(click(side, price, control)));
    }

    private void released(Press p) {
        long now = System.nanoTime();
        switch (p) {
            case CellPress c -> {
                if (hoverRow != c.row || canvas.sizeColumn(hoverX) != c.side) {
                    return;
                }
                if (!c.shown.allowed()) {
                    ticket.hint(c.shown.blocked());
                    flash(c.row);
                    return;
                }
                // The market may have moved since the button went down. Only the order that was shown may go out.
                place(c.shown, c.row, now);
            }
            case ClosePress x -> {
                if (hoverRow == x.row && canvas.orderColumn(hoverX) == x.side && canvas.onClose(hoverX)) {
                    orders().cancel(x.orders);
                }
            }
            case DragPress d -> {
                if (hoverRow < 0 || hoverRow == d.row) {
                    return;
                }
                Decision move = orders().decide(new Intent.Move(d.order.id(), grid.priceAt(hoverRow)));
                if (move.allowed()) {
                    place(move, hoverRow, now);
                } else {
                    ticket.hint(move.blocked());
                    flash(hoverRow);
                }
            }
        }
    }

    private void flash(int row) {
        flashRow = row;
        flashUntil = System.nanoTime() + FLASH;
        dirty = true;
    }

    // Orders

    private void place(Decision shown, int row, long clickedAt) {
        if (!ticket.place(shown, clickedAt)) {
            flash(row);
        }
    }

    private void trade(QuickOrder q) {
        Decision d = orders().decide(intent(q));
        if (d.allowed()) {
            ticket.place(d, System.nanoTime());
        } else {
            ticket.hint(d.blocked());
        }
    }

    private Intent click(Side side, long price, boolean marketable) {
        return new Intent.Click(side, price, orderBar.quantity(), orderBar.hours(), marketable);
    }

    /** What an order button would send at this moment. */
    private Intent intent(QuickOrder q) {
        return q.quote == null ? new Intent.Market(q.side, orderBar.quantity(), orderBar.hours())
                : new Intent.AtQuote(q.side, q.quote, quote(q.atBid()), orderBar.offset() * Px.CENT, orderBar.quantity(), orderBar.hours());
    }

    /** The best bid or ask now, or 0. */
    private long quote(boolean bid) {
        Top top = market.top();
        return top == null ? 0 : bid ? top.bid() : top.ask();
    }

    private void offsetChosen() {
        dirty = true;
        quickBar.offset(orderBar.offset());
    }

    private void hoursChosen() {
        dirty = true;
        allowMarketOrders();
        if (orderBar.hours() == Hours.EXT) {
            ticket.extendedHours();
        }
    }

    /** Market orders need regular hours and REG. */
    private void allowMarketOrders() {
        quickBar.allowMarketOrders(session == Session.REGULAR && orderBar.hours() == Hours.REG);
    }

    // Drawing

    /** @param found the levels that Genesis found in the charts of this window. Cheap if they are the same */
    void pivots(List<KeyLevels.Level> found) {
        if (!found.equals(pivots)) {
            pivots = found;
            drawnLevels = null;
        }
    }

    /** Runs once per screen refresh. */
    public void frame(long now) {
        // Read the versions first: a change that lands during this frame is then drawn in the next one.
        long marketVersion = market.version();
        long ordersVersion = orders().version();
        Top top = market.top();
        boolean fresh = marketVersion != drawnMarket;

        halt();
        if (canvas.takeRedraw()) {
            grid.resize(canvas.visibleRows());
            dirty = true;
        }
        session(orders().session());
        long price = marketPrice(top);
        if (price > 0 && grid.follow(price, canvas.isHover() || press != null, now)) {
            titleBar.zoom(grid);
            dirty = true;
        }
        if (flashRow >= 0 && System.nanoTime() > flashUntil) {
            flashRow = -1;
            dirty = true;
        }
        if (drawings.version() != drawnDrawings || !stock.levels().equals(drawnLevels)) {
            drawnDrawings = drawings.version();
            drawnLevels = stock.levels();
            levels = new LadderCanvas.Levels(symbol == null ? List.of() : drawings.levels(symbol), Color.web(drawings.color()),
                    drawings.showsKeyLevels() ? drawnLevels.all() : List.of(), pivots);
            dirty = true;
        }
        if (canvas.showsVolume() && now >= nextVolume) {
            nextVolume = now + VOLUME_EVERY;
            long version = stock.trades() == null ? 0 : stock.trades().version();
            dirty |= version != drawnVolume;
            drawnVolume = version;
        }
        boolean nowSilent = feed.isSilent() || market.isDepthLate();
        if (nowSilent != silent || market.settledSince(drawnDepth)) {
            silent = nowSilent;
            dirty = true;
        }
        if ((dirty || fresh || ordersVersion != drawnOrders) && canvas.isShown()) {
            drawnDepth = System.nanoTime();
            depth.rebuild(silent ? List.of() : market.books(), grid, market.live());
            AccountFeed.Snapshot account = orders().account();
            canvas.draw(grid, depth, top, volume(), levels, haltLevels(), orders().working(), account == null ? null : account.position(), session, hoverRow, flashRow,
                    ghost(), press instanceof DragPress d ? d.order.id() : null, silent, message());
            if (ordersVersion != drawnOrders) {
                nextRefresh = 0;
            }
            drawnMarket = marketVersion;
            drawnOrders = ordersVersion;
            dirty = false;
            if (fresh && top != null) {
                drawTimes.add(System.nanoTime() - top.arrival().nanos());
            }
        }
        if (now >= nextRefresh) {
            nextRefresh = now + 100_000_000L;
            FeedEvent.Limits limits = limits();
            if (haltWatch.look(top, limits)) {
                onNearHalt.run();
            }
            if (factsBar != null) {
                factsBar.show(symbol, top, stock.levels(), stock.usualVolume(), limits, haltWatch.isNear());
            }
            surroundings(top);
        }
    }

    /**
     * Shows or hides the bar about a halt. It takes the place of the ladder's first rows, and all other rows stay exactly
     * where they were: a click must never land on another price because of it.
     */
    private void halt() {
        boolean was = haltBar.view().isVisible();
        haltBar.show(market.halt(), Instant.now());
        boolean is = haltBar.view().isVisible();
        if (is != was && canvas.getHeight() > 0) {
            if (canvas.takeRedraw()) {
                grid.resize(canvas.visibleRows());
            }
            layout();
            canvas.takeRedraw();
            grid.resizeTop(canvas.visibleRows());
            press = null;
            hoverRow = hoverRow < 0 ? -1 : Math.max(-1, hoverRow + (is ? -HaltBar.ROWS : HaltBar.ROWS));
            dirty = true;
        }
    }

    /** What traded at the prices in view. */
    private LadderCanvas.Volume volume() {
        DayTrades all = stock.trades();
        if (!canvas.showsVolume() || all == null || !grid.placed()) {
            return new LadderCanvas.Volume(Map.of(), symbol == null);
        }
        long half = grid.increment() / 2;
        return new LadderCanvas.Volume(all.shares(grid.priceAt(grid.rows() - 1) - half, grid.priceAt(0) + half), all.isWhole());
    }

    /**
     * At which prices it halts now, or null. The exchanges have limits in regular hours only, and the newest ones may just stay
     * there afterwards (VERIFY whether any are sent at the close).
     */
    private FeedEvent.Limits limits() {
        FeedEvent.Limits newest = market.limits();
        long ahead = orders().ahead();
        return newest != null && MarketHours.isSameRegular(newest.time().getEpochSecond() + ahead, Instant.now().getEpochSecond() + ahead) ? newest : null;
    }

    private List<Halt.Level> haltLevels() {
        Halt h = market.halt();
        return h == null ? List.of() : h.levels();
    }

    /**
     * The preview: what a click or drop here would do. While the button is down it shows what was pressed.
     * An order waiting for Send stays on the ladder while the mouse is elsewhere.
     */
    private LadderCanvas.Ghost ghost() {
        if (!orders().canTrade() || !grid.placed()) {
            return null;
        }
        QuickOrder hovered = quickBar.hovered();
        if (hovered != null) {
            return ghost(orders().decide(intent(hovered)));
        }
        if (hoverRow >= 0) {
            long price = grid.priceAt(hoverRow);
            if (press instanceof DragPress drag) {
                return ghost(orders().decide(new Intent.Move(drag.order.id(), price)), hoverRow, price);
            }
            if (press instanceof CellPress c) {
                return ghost(c.shown, c.row, c.price);
            }
            Side side = canvas.sizeColumn(hoverX);
            if (side != null) {
                return ghost(orders().decide(click(side, price, control)), hoverRow, price);
            }
        }
        return ticket.waiting() == null ? null : ghost(ticket.waiting());
    }

    /** At the order's own price. */
    private LadderCanvas.Ghost ghost(Decision d) {
        if (d.request() == null) {
            return null;
        }
        boolean buy = d.request().instruction().side() == Side.BUY;
        long price = d.request().price();
        if (price == 0) {
            return ghost(d, quoteRow(!buy), quote(!buy));
        }
        // A resting limit sits with its own side's sizes, and one that crosses with the other side's.
        long row = d.request().type() == OrderRequest.Type.STOP ? grid.rowOf(price)
                : buy != d.crosses() ? grid.bidRow(price) : grid.askRow(price);
        return ghost(d, grid.indexOf(row), price);
    }

    private long quoteRow(boolean bid) {
        return grid.indexOf(bid ? grid.bidRow(quote(true)) : grid.askRow(quote(false)));
    }

    /** @param index the row on screen, which may be above or below what is visible */
    private LadderCanvas.Ghost ghost(Decision d, long index, long price) {
        if (d.request() == null || price <= 0) {
            return null;
        }
        // Off screen: point the way from the nearest edge, so it is not taken for that row's price.
        String away = index < 0 ? "▲ " : index >= grid.rows() ? "▼ " : "";
        Side side = d.request().instruction().side();
        long shares = !d.allowed() ? 0 : side == Side.BUY ? d.request().shares() : -d.request().shares();
        return new LadderCanvas.Ghost(side, Math.clamp(index, 0, grid.rows() - 1), away + d.label(), !d.allowed(), shares, price);
    }

    private String message() {
        if (symbol == null) {
            return Look.NO_SYMBOL;
        }
        FeedEvent.State state = market.state();
        return switch (state.status()) {
            case CONNECTING -> "Connecting…";
            case FAILED -> state.detail();
            case RECONNECTING -> "Reconnecting: " + state.detail();
            case LIVE -> grid.placed() ? "" : "Waiting for the first price";
        };
    }

    private void session(Session now) {
        if (now == session) {
            return;
        }
        boolean first = session == null;
        boolean wasRegular = session == Session.REGULAR;
        session = now;
        dirty = true;
        nextRefresh = 0;
        if (first || wasRegular != (now == Session.REGULAR)) {
            orderBar.choose(now == Session.REGULAR ? Hours.REG : Hours.EXT);
            if (!first) {
                glowUntil = System.nanoTime() + 3 * FLASH;
            }
        }
    }

    /** Everything around the ladder. */
    private void surroundings(Top top) {
        titleBar.session(session);
        titleBar.shorting(symbol != null, market.shorting());
        titleBar.scrolled(symbol != null && grid.placed() && !grid.following());
        orderBar.glow(System.nanoTime() < glowUntil);
        allowMarketOrders();
        if (symbol == null) {
            positionStrip.clear();
        } else {
            DayResult today = day.of(symbol, top == null || top.last() <= 0 ? null : Px.toDecimal(top.last()));
            positionStrip.show(orders(), top, today == null ? null : today.best());
        }
        messageBar.refresh();
    }

    /** Extra lines for the timing box. */
    public String timings() {
        String text = String.format(Locale.US, "%nladder drawn        p50 %5.1f  p99 %5.1f ms", drawTimes.percentile(50), drawTimes.percentile(99));
        return orders().clickToSent() < 0 ? text : text + String.format(Locale.US, "%nlast order  click to sent %.2f  answer %.0f ms",
                orders().clickToSent() / 1e6, orders().roundTrip() / 1e6);
    }
}
