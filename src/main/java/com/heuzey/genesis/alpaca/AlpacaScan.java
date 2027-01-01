package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.feed.ShareClass;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.scanner.ListedStocks;
import com.heuzey.genesis.scanner.Listing;
import com.heuzey.genesis.scanner.ScanSource;
import com.heuzey.genesis.scanner.Traded;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;

/**
 * All stocks at once from Alpaca, which needs the plan with all exchanges. On 2026-12-31 the snapshots of 5,900 stocks came
 * in 0.3 seconds. They only go by REST, so nothing here can disturb the stream with the trades.
 *
 * <p>A snapshot has the closing price of the day before as it was then: after a reverse split of 1:40 the stock seems to be up
 * 4,000%. So that price comes from the candles instead, where Alpaca takes splits into account.
 */
public final class AlpacaScan implements ScanSource {

    /** How many stocks go into one request. */
    private static final int STOCKS = 1_000;
    private static final int NEWS_STOCKS = 50;
    private static final int AT_ONCE = 4;
    private static final int ROWS = 10_000;
    /** Enough for twenty trading days, with holidays. */
    private static final int DAYS = 35;
    /** An article about more stocks than this is a list of movers, and says nothing about why one moves. */
    private static final int MOST_STOCKS = 4;
    private static final int MOST_NEWS_PAGES = 5;

    private interface Request {
        void run(String symbols) throws IOException, InterruptedException;
    }

    private final AlpacaRest rest;
    private final ListedStocks stocks;
    private final AlpacaSplits splits;
    /** The list of all stocks, and its day. It is large, so it is not read again if only Alpaca did not answer. */
    private Map<String, String> names = Map.of();
    private LocalDate namesOn;

    public AlpacaScan(AlpacaRest rest, ListedStocks stocks, AlpacaSplits splits) {
        this.rest = rest;
        this.stocks = stocks;
        this.splits = splits;
    }

    @Override
    public synchronized Map<String, Listing> listings(LocalDate day) throws IOException, InterruptedException {
        if (!day.equals(namesOn)) {
            names = stocks.read();
            namesOn = day;
        }
        Map<String, Deque<long[]>> days = new ConcurrentHashMap<>();
        forAll(names.keySet(), STOCKS, symbols -> bars(symbols, "1Day", day.minusDays(DAYS), (symbol, n) -> {
            if (date(n).isBefore(day)) {
                // One stock comes in one answer after the other, so no two threads have the same.
                Deque<long[]> last = days.computeIfAbsent(symbol, s -> new ArrayDeque<>());
                last.addLast(new long[]{Px.of(n.path("c").decimalValue()), n.path("v").asLong(0)});
                if (last.size() > Listing.DAYS) {
                    last.removeFirst();
                }
            }
        }));
        Map<String, Split> today = splits.on(day);
        Map<String, Listing> all = new HashMap<>();
        names.forEach((symbol, name) -> {
            Deque<long[]> last = days.getOrDefault(symbol, new ArrayDeque<>());
            all.put(symbol, new Listing(symbol, name, last.isEmpty() ? 0 : last.getLast()[0], (long) last.stream().mapToLong(d -> d[1]).average().orElse(0), today.get(symbol)));
        });
        return all;
    }

    @Override
    public Map<String, Traded> traded(Collection<String> symbols, LocalDate day) throws IOException, InterruptedException {
        Map<String, Traded> all = new ConcurrentHashMap<>();
        forAll(symbols, STOCKS, some -> rest.get("/v2/stocks/snapshots?symbols=" + some + "&feed=sip", "the scanner").forEachEntry((symbol, n) -> {
            Traded t = traded(n, day);
            if (t != null) {
                all.put(ShareClass.withSlash(symbol), t);
            }
        }));
        return all;
    }

    /** Null if it did not trade on this day. */
    static Traded traded(JsonNode snapshot, LocalDate day) {
        JsonNode trade = snapshot.path("latestTrade");
        Instant at = Json.time(trade, "t");
        if (at == null || !LocalDate.ofInstant(at, FeedInfo.MARKET).equals(day)) {
            return null;
        }
        // A small or late trade can be far from the market. Alpaca leaves those out of the prices of its candles.
        JsonNode minute = snapshot.path("minuteBar");
        boolean counts = AlpacaMessages.setsLast(trade) || Json.time(minute, "t") == null || !date(minute).equals(day);
        JsonNode price = counts ? trade.path("p") : minute.path("c");
        JsonNode daily = snapshot.path("dailyBar");
        boolean isToday = Json.time(daily, "t") != null && date(daily).equals(day);
        return price.isNumber() && price.decimalValue().signum() > 0 ? new Traded(Px.of(price.decimalValue()), isToday ? daily.path("v").asLong(0) : Traded.UNKNOWN,
                AlpacaMessages.isNew(trade) ? at : null) : null;
    }

    @Override
    public Map<String, Long> volumes(Collection<String> symbols, LocalDate day) throws IOException, InterruptedException {
        Map<String, Long> all = new ConcurrentHashMap<>();
        forAll(symbols, STOCKS, some -> bars(some, "1Hour", day, (symbol, n) -> {
            if (date(n).equals(day)) {
                all.merge(symbol, n.path("v").asLong(0), Long::sum);
            }
        }));
        return all;
    }

    @Override
    public Map<String, Headline> news(Collection<String> symbols, Instant since) throws IOException, InterruptedException {
        Map<String, Headline> all = new ConcurrentHashMap<>();
        forAll(symbols, NEWS_STOCKS, some -> {
            String next = "";
            int pages = 0;
            do {
                JsonNode answer = rest.get("/v1beta1/news?symbols=" + some + "&start=" + since + "&sort=desc&limit=50&include_content=false" + page(next), "news");
                for (JsonNode n : answer.path("news")) {
                    Headline h = AlpacaNews.headline(n);
                    if (h != null && h.symbols().size() <= MOST_STOCKS) {
                        // They come by their last change, which can be later than that of a newer one.
                        h.symbols().stream().map(ShareClass::withSlash).filter(symbols::contains).forEach(s -> all.merge(s, h, (a, b) -> b.time().isAfter(a.time()) ? b : a));
                    }
                }
                next = answer.path("next_page_token").asString("");
            } while (!next.isEmpty() && ++pages < MOST_NEWS_PAGES);
        });
        return all;
    }

    private static LocalDate date(JsonNode bar) {
        return LocalDate.ofInstant(Instant.parse(bar.path("t").asString()), FeedInfo.MARKET);
    }

    private static String page(String token) {
        return token.isEmpty() ? "" : "&page_token=" + URLEncoder.encode(token, StandardCharsets.UTF_8);
    }

    /** All candles of these stocks since the beginning of a day, those of each stock oldest first. */
    private void bars(String symbols, String size, LocalDate from, BiConsumer<String, JsonNode> use) throws IOException, InterruptedException {
        String next = "";
        do {
            JsonNode answer = rest.get("/v2/stocks/bars?symbols=" + symbols + "&timeframe=" + size + "&start=" + from.atStartOfDay(FeedInfo.MARKET).toInstant()
                    + "&limit=" + ROWS + "&adjustment=split&feed=sip&sort=asc" + page(next), "the scanner");
            answer.path("bars").forEachEntry((symbol, list) -> list.forEach(n -> use.accept(ShareClass.withSlash(symbol), n)));
            next = answer.path("next_page_token").asString("");
        } while (!next.isEmpty());
    }

    /** Sends a few requests at the same time, each for some of the stocks. */
    private static void forAll(Collection<String> symbols, int size, Request request) throws IOException, InterruptedException {
        List<String> all = List.copyOf(symbols);
        try (ExecutorService threads = Executors.newFixedThreadPool(AT_ONCE, Thread.ofVirtual().factory())) {
            List<Future<?>> parts = new ArrayList<>();
            for (int i = 0; i < all.size(); i += size) {
                String some = all.subList(i, Math.min(all.size(), i + size)).stream().map(AlpacaRest::symbol).collect(Collectors.joining(","));
                parts.add(threads.submit(() -> {
                    request.run(some);
                    return null;
                }));
            }
            try {
                for (Future<?> part : parts) {
                    part.get();
                }
            } catch (ExecutionException e) {
                threads.shutdownNow();
                if (e.getCause() instanceof IOException io) {
                    throw io;
                }
                throw new IOException("Alpaca sent something unexpected for the scanner: " + e.getCause().getClass().getSimpleName());
            } catch (InterruptedException e) {
                threads.shutdownNow();
                throw e;
            }
        }
    }
}
