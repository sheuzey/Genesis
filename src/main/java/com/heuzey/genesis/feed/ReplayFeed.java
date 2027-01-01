package com.heuzey.genesis.feed;

import com.heuzey.genesis.net.Arrival;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Made-up markets for testing the display, one per symbol. Every ten seconds, 5,000 trades arrive within one second. */
public final class ReplayFeed implements TradeFeed {

    public static final int BURST = 5_000;
    private static final String HALTED = "HALT";
    private static final int TICK_MS = 2;
    private static final int CYCLE_TICKS = 10_000 / TICK_MS;
    private static final int BURST_TICKS = 1_000 / TICK_MS;
    private static final int DEPTH_TICKS = 50 / TICK_MS;
    private static final int LEVELS = 40;
    private static final String[] EXCHANGES = {"V", "Q", "P", "N", "K", "Z", "D"};

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("replay").factory());
    private final Random random = new Random(7);
    // Used on the timer thread only. A market keeps its price while nobody looks.
    private final Map<String, Market> markets = new HashMap<>();
    private volatile List<StockHalt> halted = List.of();
    private TradeListener watching;

    public ReplayFeed() {
        timer.scheduleAtFixedRate(() -> markets.values().forEach(m -> {
            m.tick();
            m.depthTick();
        }), TICK_MS, TICK_MS, TimeUnit.MILLISECONDS);
    }

    @Override
    public void subscribe(String symbol, TradeListener listener) {
        timer.execute(() -> {
            Market m = markets.computeIfAbsent(symbol, Market::new);
            if (m.listeners.isEmpty()) {
                m.tick = 0;
            }
            m.listeners.add(listener);
            listener.on(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
            if (m.halt() != null) {
                listener.on(new FeedEvent.HaltChange(symbol, m.halt()));
            }
            if (m.halts != null) {
                listener.on(m.halts.limits(symbol, Instant.now()));
            }
        });
    }

    @Override
    public void unsubscribe(TradeListener listener) {
        timer.execute(() -> markets.values().forEach(m -> m.listeners.remove(listener)));
    }

    @Override
    public synchronized void watch(Set<String> symbols, TradeListener listener) {
        if (watching != null) {
            unsubscribe(watching);
        }
        watching = symbols.isEmpty() ? null : listener;
        symbols.forEach(s -> subscribe(s, listener));
    }

    @Override
    public FeedInfo info() {
        return FeedInfo.REPLAY;
    }

    @Override
    public void close() {
        timer.shutdownNow();
    }

    /** The one stock that is ever halted acts from now on, also while no window shows it. */
    @Override
    public List<StockHalt> halts() {
        timer.execute(() -> markets.computeIfAbsent(HALTED, Market::new));
        return halted;
    }

    /** The first price of a stock, in {@link Px} units. */
    public static long startsAt(String symbol) {
        return 100 * switch (symbol) {
            case HALTED -> MadeUpHalt.PRICE;
            case "RUNR" -> 742;
            case "SQZE" -> 1_315;
            case "LOWF" -> 388;
            case "NEWS" -> 560;
            case "FADE" -> 215;
            default -> 10_000;
        };
    }

    /** Three symbols act differently, to try the short selling rules: HARD, NOSHORT and SSR. */
    private static DepthListener.Shorting shorting(String symbol) {
        return new DepthListener.Shorting(symbol, switch (symbol) {
            case "HARD" -> DepthListener.Borrow.HARD;
            case "NOSHORT" -> DepthListener.Borrow.NONE;
            default -> DepthListener.Borrow.EASY;
        }, symbol.equals("HARD") ? new BigDecimal("18.5") : null, symbol.equals("SSR"));
    }

    /** Depth around the same prices the trades print at. */
    public DepthFeed depth() {
        return new DepthFeed() {
            @Override
            public void subscribe(String symbol, DepthListener listener) {
                timer.execute(() -> {
                    Market m = markets.computeIfAbsent(symbol, Market::new);
                    m.depthListeners.add(listener);
                    listener.onState(new FeedEvent.State(FeedEvent.Status.LIVE, ""));
                    listener.onShorting(shorting(symbol));
                    listener.onHalted(m.isHalted());
                });
            }

            @Override
            public void unsubscribe(DepthListener listener) {
                timer.execute(() -> markets.values().forEach(m -> m.depthListeners.remove(listener)));
            }

            @Override
            public void close() {
                // The timer stops with the feed.
            }
        };
    }

    /** Made-up headlines, with a new one now and then. */
    public NewsFeed news() {
        return new MadeUpNews(timer);
    }

    /** Made-up candles that end at the price where the market began, and go on with its own trades. */
    public PriceHistory history() {
        return new PriceHistory() {
            @Override
            public List<Bar> minutes(String symbol, int size, Instant from) throws Exception {
                return read(symbol).stream().filter(b -> b.time() >= from.getEpochSecond()).toList();
            }

            @Override
            public Older older() {
                return (symbol, size, before) -> timer.submit(() -> markets.computeIfAbsent(symbol, Market::new).older(size, before.getEpochSecond())).get();
            }

            @Override
            public List<Bar> days(String symbol) throws Exception {
                List<Bar> minutes = read(symbol);
                List<Bar> days = MadeUpHistory.days(minutes.getFirst());
                days.addAll(minutes);
                return days;
            }

            @Override
            public Trades trades(String symbol, Instant from, Instant to) throws Exception {
                return new Trades(MadeUpHistory.trades(read(symbol), from.getEpochSecond(), to.getEpochSecond()), true);
            }

            private List<Bar> read(String symbol) throws Exception {
                return timer.submit(() -> markets.computeIfAbsent(symbol, Market::new).minutes()).get();
            }
        };
    }

    private final class Market {
        private final String symbol;
        private final List<TradeListener> listeners = new ArrayList<>();
        private final List<DepthListener> depthListeners = new ArrayList<>();
        /** Resting size by price in cents, one map per book, so depth changes gradually. */
        private final List<Map<Long, Long>> resting = List.of(new HashMap<>(), new HashMap<>());
        private long id;
        private long tick;
        /** Only the symbol HALT is ever halted. Null for the others. */
        private final MadeUpHalt halts;
        private long open;
        private long cents;
        private long lastCents;
        private long volume;
        private long depthTick;
        /** Null until a chart asks. */
        private List<Bar> older;
        private final List<Bar> minutes = new ArrayList<>();
        /** The price at the start of older candles, by their time, so that what comes before fits. */
        private final Map<Long, Long> opened = new HashMap<>();

        Market(String symbol) {
            this.symbol = symbol;
            halts = symbol.equals(HALTED) ? new MadeUpHalt() : null;
            cents = startsAt(symbol) / 100;
            lastCents = cents;
        }

        private Halt halt() {
            return halts == null ? null : halts.halt();
        }

        private boolean isHalted() {
            return halt() != null && halt().isOn();
        }

        private void actHalts() {
            Halt before = halt();
            boolean was = isHalted();
            open += TICK_MS;
            cents = halts.next(open, cents, Instant.now());
            if (halt() != before) {
                if (isHalted() != was) {
                    depthListeners.forEach(l -> l.onHalted(isHalted()));
                }
                if (halt() != null) {
                    send(new FeedEvent.HaltChange(symbol, halt()));
                    halted = List.of(new StockHalt(symbol, halt()));
                }
                send(halts.limits(symbol, Instant.now()));
            }
        }

        private List<Bar> minutes() {
            if (older == null) {
                older = MadeUpHistory.minutes(symbol, minutes.isEmpty() ? Instant.now().getEpochSecond() : minutes.getFirst().time(),
                        minutes.isEmpty() ? cents * 100 : minutes.getFirst().open());
            }
            List<Bar> all = new ArrayList<>(older);
            all.addAll(minutes);
            return all;
        }

        /** Goes on before a candle that it gave earlier, or before the minutes. */
        private List<Bar> older(int size, long before) {
            List<Bar> known = minutes();
            Bar oldest = known.getFirst();
            if (before > oldest.time()) {
                return known.stream().filter(b -> b.time() < before).toList();
            }
            if (before < oldest.time() - MadeUpHistory.OLDEST_MINUTES) {
                return List.of();
            }
            List<Bar> result = MadeUpHistory.candles(new Random(symbol.hashCode() + before), before, opened.getOrDefault(before, oldest.open()), size, 5_000);
            opened.put(result.getFirst().time(), result.getFirst().open());
            return result;
        }

        private void addToMinute(long price, long shares) {
            long time = Instant.now().getEpochSecond() / 60 * 60;
            Bar last = minutes.isEmpty() ? null : minutes.getLast();
            if (last != null && last.time() == time) {
                minutes.set(minutes.size() - 1, last.trade(price, shares));
                return;
            }
            minutes.add(Bar.first(time, price, shares));
            if (last != null) {
                depthListeners.forEach(l -> l.onMinute(last));
            }
        }

        private void depthTick() {
            if (depthListeners.isEmpty() || depthTick++ % DEPTH_TICKS != 0) {
                return;
            }
            String[] names = {"NYSE_BOOK", "NASDAQ_BOOK"};
            for (int b = 0; b < names.length; b++) {
                Map<Long, Long> sizes = resting.get(b);
                sizes.keySet().removeIf(p -> Math.abs(p - cents) > 2 * LEVELS);
                List<DepthListener.Level> bids = new ArrayList<>();
                List<DepthListener.Level> asks = new ArrayList<>();
                for (int i = 1; i <= LEVELS; i++) {
                    bids.add(level(sizes, cents - i));
                    asks.add(level(sizes, cents + i));
                }
                DepthListener.Book book = new DepthListener.Book(names[b], symbol, bids, asks, Arrival.now());
                depthListeners.forEach(l -> l.onBook(book));
            }
            DepthListener.Top top = new DepthListener.Top(symbol, (cents - 1) * 100, (cents + 1) * 100, lastCents * 100, volume, Arrival.now());
            depthListeners.forEach(l -> l.onTop(top));
        }

        private DepthListener.Level level(Map<Long, Long> sizes, long price) {
            long size = sizes.computeIfAbsent(price, p -> 100L * (1 + random.nextInt(price % 5 == 0 ? 40 : 15)));
            if (random.nextInt(12) == 0) {
                size = Math.max(100, size + 100L * (random.nextInt(7) - 3));
                sizes.put(price, size);
            }
            return new DepthListener.Level(price * 100, size);
        }

        private void tick() {
            if (halts != null) {
                actHalts();
            }
            if (listeners.isEmpty() || isHalted()) {
                return;
            }
            long phase = tick++ % CYCLE_TICKS;
            // Two quiet seconds first, then the burst, then quiet again.
            boolean burst = halts == null && phase >= 2 * BURST_TICKS && phase < 3 * BURST_TICKS;
            int trades = burst ? BURST / BURST_TICKS : phase % 25 == 0 ? 1 : 0;
            for (int i = 0; i < trades; i++) {
                if (random.nextInt(4) == 0) {
                    cents += random.nextInt(3) - 1;
                    send(new FeedEvent.Quote(symbol, price(cents - 1), price(cents + 1)));
                }
                String exchange = EXCHANGES[random.nextInt(EXCHANGES.length)];
                BigDecimal size = BigDecimal.valueOf(random.nextInt(5) == 0 ? 1 + random.nextInt(99) : 100L * (1 + random.nextInt(20)));
                lastCents = cents + random.nextInt(3) - 1;
                volume += size.longValue();
                addToMinute(lastCents * 100, size.longValue());
                send(new FeedEvent.Trade(symbol, ++id, exchange, price(lastCents), size,
                        Instant.now(), Arrival.now()));
                if (id % 97 == 0) {
                    send(new FeedEvent.Cancel(symbol, exchange, id));
                } else if (id % 61 == 0) {
                    send(new FeedEvent.Correction(symbol, exchange, id, id + 1_000_000_000L, price(cents), size));
                }
            }
        }

        private void send(FeedEvent event) {
            listeners.forEach(l -> l.on(event));
        }
    }

    private static BigDecimal price(long cents) {
        return BigDecimal.valueOf(cents, 2);
    }
}
