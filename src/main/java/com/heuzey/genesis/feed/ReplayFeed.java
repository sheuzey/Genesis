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
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Made-up markets for testing the display, one per symbol. Every ten seconds, 5,000 trades arrive within one second. */
public final class ReplayFeed implements TradeFeed {

    public static final int BURST = 5_000;
    private static final int TICK_MS = 2;
    private static final int CYCLE_TICKS = 10_000 / TICK_MS;
    private static final int BURST_TICKS = 1_000 / TICK_MS;
    private static final int DEPTH_TICKS = 50 / TICK_MS;
    private static final int LEVELS = 40;
    private static final String[] EXCHANGES = {"V", "Q", "P", "N", "K", "Z", "D"};

    private static final long NEWS_EVERY_MS = 30_000;

    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().daemon().name("replay").factory());
    private final Random random = new Random(7);
    // Used on the timer thread only. A market keeps its price while nobody looks.
    private final Map<String, Market> markets = new HashMap<>();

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
            listener.on(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
        });
    }

    @Override
    public void unsubscribe(TradeListener listener) {
        timer.execute(() -> markets.values().forEach(m -> m.listeners.remove(listener)));
    }

    @Override
    public FeedInfo info() {
        return FeedInfo.REPLAY;
    }

    @Override
    public void close() {
        timer.shutdownNow();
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
                    markets.computeIfAbsent(symbol, Market::new).depthListeners.add(listener);
                    listener.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
                    listener.onShorting(shorting(symbol));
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
        return new NewsFeed() {
            /** What one listener gets. */
            private final class Reader {
                private final String symbol;
                private final Listener listener;
                private final List<Headline> older;
                private int sent;
                private int added;

                Reader(String symbol, Listener listener) {
                    this.symbol = symbol;
                    this.listener = listener;
                    older = MadeUpNews.until(symbol, Instant.now());
                }

                void begin() {
                    listener.onState(new FeedEvent.State(FeedEvent.Status.LIVE, "", Instant.now()));
                    more();
                }

                void more() {
                    int end = Math.min(older.size(), sent + MadeUpNews.AT_ONCE);
                    older.subList(sent, end).forEach(listener::onHeadline);
                    sent = end;
                    listener.onReach(Headline.Kind.ALL, sent == older.size() ? Instant.MIN : older.get(sent - 1).time());
                }

                void add() {
                    added++;
                    listener.onHeadline(MadeUpNews.one(symbol, MadeUpNews.ALL + added, Instant.now()));
                }
            }

            // Used on the timer thread only.
            private final Map<Listener, Reader> readers = new HashMap<>();
            private ScheduledFuture<?> adding;

            @Override
            public void subscribe(String symbol, Listener listener) {
                timer.execute(() -> {
                    if (adding == null) {
                        adding = timer.scheduleAtFixedRate(() -> readers.values().forEach(Reader::add), NEWS_EVERY_MS, NEWS_EVERY_MS, TimeUnit.MILLISECONDS);
                    }
                    Reader reader = new Reader(symbol, listener);
                    readers.put(listener, reader);
                    reader.begin();
                });
            }

            @Override
            public void unsubscribe(Listener listener) {
                timer.execute(() -> readers.remove(listener));
            }

            @Override
            public void more(String symbol, Set<Headline.Kind> kinds) {
                timer.execute(() -> readers.values().stream().filter(r -> r.symbol.equals(symbol)).forEach(Reader::more));
            }
        };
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
        private long cents = 10_000;
        private long lastCents = cents;
        private long volume;
        private long depthTick;
        /** Null until a chart asks. */
        private List<Bar> older;
        private final List<Bar> minutes = new ArrayList<>();
        /** The price at the start of older candles, by their time, so that what comes before fits. */
        private final Map<Long, Long> opened = new HashMap<>();

        Market(String symbol) {
            this.symbol = symbol;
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
            if (listeners.isEmpty()) {
                return;
            }
            long phase = tick++ % CYCLE_TICKS;
            // Two quiet seconds first, then the burst, then quiet again.
            boolean burst = phase >= 2 * BURST_TICKS && phase < 3 * BURST_TICKS;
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
