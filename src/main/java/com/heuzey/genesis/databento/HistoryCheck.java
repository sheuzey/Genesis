package com.heuzey.genesis.databento;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.TreeSet;

/**
 * Tries Databento with one past minute of one stock, which works without the monthly plan. The records go through the same
 * code as the live ones, and the quotes of the exchanges have to agree with the official best quote.
 */
public final class HistoryCheck {

    private static final Duration LENGTH = Duration.ofMinutes(1);
    /** Where the exchanges' quotes were before the minute, for those that do not change during it. */
    private static final Duration BEFORE = Duration.ofMinutes(30);
    /** Data of the last 24 hours needs the monthly plan. */
    private static final Duration AGE = Duration.ofHours(24).plus(LENGTH).plusMinutes(5);
    private static final LocalTime USUAL = LocalTime.of(10, 0);
    private static final int MOST_LINES = 12;
    private static final int MOST_HOLIDAYS = 4;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS", Locale.US).withZone(FeedInfo.MARKET);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a", Locale.US).withZone(FeedInfo.MARKET);

    /** One download. */
    private record Part(String schema, Instant from, Instant to) {
    }

    /** One file with the record it stands at. */
    private static final class Source {
        private final DbnReader reader;
        private DbnRecord record;
        private long at;

        Source(InputStream in) throws IOException {
            reader = new DbnReader(in);
            reader.header();
        }

        boolean next() throws IOException {
            record = reader.next();
            if (record != null) {
                at = received(record);
            }
            return record != null;
        }
    }

    private final DatabentoRest rest;
    private final String symbol;
    private final Instant start;
    private final List<Part> parts;

    // What came
    private final Map<Integer, Integer> records = new HashMap<>();
    private final Map<String, FeedEvent.VenueQuote> venues = new HashMap<>();
    private final TreeSet<String> venuesSeen = new TreeSet<>();
    private final List<String> marketStatus = new ArrayList<>();
    private final List<String> venueStatus = new ArrayList<>();
    private final List<String> ranges = new ArrayList<>();
    private final List<Long> tradeDelays = new ArrayList<>();
    private final List<Long> quoteDelays = new ArrayList<>();
    private final Map<Long, Integer> perSecond = new HashMap<>();
    private FeedEvent.Quote market;
    private int trades;
    private int setLast;
    private long shares;
    private long compared;
    private long sameBid;
    private long sameAsk;

    /** @param start the minute to look at */
    public HistoryCheck(DatabentoRest rest, String symbol, Instant start) {
        this.rest = rest;
        this.symbol = symbol;
        this.start = start;
        Instant end = start.plus(LENGTH);
        // Whole days cost no more than parts of them, and there is little of it.
        Instant day = start.truncatedTo(ChronoUnit.DAYS);
        parts = List.of(new Part("trades", start, end), new Part("cmbp-1", start, end), new Part("mbp-1", start, end), new Part("bbo-1m", start.minus(BEFORE), start),
                new Part("status", day, end), new Part("statistics", day, end));
    }

    /** 10:00 in New York on the newest day with trades that the free credit covers. Data that is not there costs nothing, which shows holidays. */
    public static HistoryCheck newest(DatabentoRest rest, String symbol, Instant now) throws IOException, InterruptedException {
        Instant start = usual(now);
        for (int i = 0; i < MOST_HOLIDAYS && rest.cost("trades", symbol, start, start.plus(LENGTH)).signum() == 0; i++) {
            // From the day before, as if that were the newest there is.
            start = usual(start.plus(AGE).minus(Duration.ofHours(12)));
        }
        return new HistoryCheck(rest, symbol, start);
    }

    /** The same without knowing about holidays. */
    static Instant usual(Instant now) {
        ZonedDateTime newest = now.minus(AGE).atZone(FeedInfo.MARKET);
        LocalDate day = newest.toLocalTime().isBefore(USUAL) ? newest.toLocalDate().minusDays(1) : newest.toLocalDate();
        while (day.getDayOfWeek() == DayOfWeek.SATURDAY || day.getDayOfWeek() == DayOfWeek.SUNDAY) {
            day = day.minusDays(1);
        }
        return day.atTime(USUAL).atZone(FeedInfo.MARKET).toInstant();
    }

    public Instant start() {
        return start;
    }

    public String title() {
        return symbol + ", one minute from " + DAY.format(start) + " in New York";
    }

    /** What it takes from the credit, in dollars. */
    public BigDecimal cost() throws IOException, InterruptedException {
        BigDecimal all = BigDecimal.ZERO;
        for (Part p : parts) {
            all = all.add(rest.cost(p.schema, symbol, p.from, p.to));
        }
        return all;
    }

    /** Downloads the minute and checks it. @param name how the files begin, with their folder */
    public String run(Path name) throws IOException, InterruptedException {
        List<InputStream> open = new ArrayList<>();
        try {
            PriorityQueue<Source> sources = new PriorityQueue<>(Comparator.comparingLong((Source s) -> s.at));
            for (Part p : parts) {
                Path file = name.resolveSibling(name.getFileName() + "-" + p.schema + ".dbn");
                rest.download(p.schema, symbol, p.from, p.to, file);
                open.add(new BufferedInputStream(Files.newInputStream(file)));
                Source s = new Source(open.getLast());
                if (s.next()) {
                    sources.add(s);
                }
            }
            read(sources);
        } finally {
            for (InputStream in : open) {
                in.close();
            }
        }
        return report();
    }

    private void read(PriorityQueue<Source> sources) throws IOException {
        Decoder decoder = new Decoder(symbol, new HaltTracker(), this::onEvent, start);
        long begin = DatabentoRest.nanos(start);
        long last = begin;
        while (!sources.isEmpty()) {
            Source s = sources.poll();
            if (s.at >= begin) {
                if (!decoder.isCaughtUp()) {
                    decoder.catchUp();
                }
                compare(s.at - last);
                last = s.at;
                count(s.record, s.at);
            }
            note(s.record);
            decoder.on(s.record, new Arrival(s.at, start));
            if (s.next()) {
                sources.add(s);
            }
        }
        if (!decoder.isCaughtUp()) {
            decoder.catchUp();
        }
    }

    /** When Databento had it, which is the order they came in. */
    private static long received(DbnRecord r) {
        return r.i64(r.type() == DbnRecord.STATUS || r.type() == DbnRecord.STATISTIC ? 16 : 32);
    }

    private void onEvent(FeedEvent event) {
        switch (event) {
            case FeedEvent.Trade t -> {
                trades++;
                setLast += t.setsLast() ? 1 : 0;
                shares += t.size().longValue();
            }
            case FeedEvent.Quote q -> market = q;
            case FeedEvent.VenueQuote v -> {
                venues.put(v.venue(), v);
                venuesSeen.add(v.venue());
            }
            default -> {
                // Halts are listed as they came.
            }
        }
    }

    /** @param nanos how long everything was as it is now */
    private void compare(long nanos) {
        if (market == null || market.bid() == null || market.ask() == null || venues.isEmpty()) {
            return;
        }
        compared += nanos;
        long bid = venues.values().stream().mapToLong(FeedEvent.VenueQuote::bid).max().orElse(0);
        long ask = venues.values().stream().mapToLong(FeedEvent.VenueQuote::ask).filter(p -> p > 0).min().orElse(0);
        sameBid += bid == Px.of(market.bid()) ? nanos : 0;
        sameAsk += ask == Px.of(market.ask()) ? nanos : 0;
    }

    private void count(DbnRecord r, long at) {
        perSecond.merge(at / 1_000_000_000L, 1, Integer::sum);
        if (r.isTradeAmongQuotes()) {
            return;
        }
        records.merge(r.type(), 1, Integer::sum);
        long delay = at - r.i64(8);
        if (r.type() == DbnRecord.TRADE) {
            tradeDelays.add(delay);
        } else if (r.type() == DbnRecord.MARKET_QUOTE) {
            quoteDelays.add(delay);
        }
    }

    private void note(DbnRecord r) {
        if (r.type() == DbnRecord.STATUS) {
            boolean whole = Decoder.isWholeMarket(r.publisher());
            (whole ? marketStatus : venueStatus).add(TIME.format(r.happened()) + "  " + (whole ? r.publisher() == 134 ? "CTA" : "UTP" : Decoder.venue(r.publisher()))
                    + "  action " + r.u16(24) + "  reason " + r.u16(26) + "  trading " + (char) r.u8(30) + "  short rule " + (char) r.u8(32));
        } else if (r.type() == DbnRecord.STATISTIC && r.length() == 80 && r.u16(56) >= 24 && r.u16(56) <= 26) {
            ranges.add(TIME.format(r.happened()) + "  " + List.of("reference", "highest", "lowest").get(r.u16(56) - 24) + " " + Px.format(r.px(32)));
        }
    }

    private String report() {
        Map<String, String> lines = new LinkedHashMap<>();
        lines.put("Trades", String.format(Locale.US, "%,d with %,d shares, %,d of them set the last price", trades, shares, setLast));
        lines.put("Smaller than a share", String.format(Locale.US, "%,d trades, which Genesis leaves out", records.getOrDefault(DbnRecord.TRADE, 0) - trades));
        lines.put("Best quote", String.format(Locale.US, "%,d changes", records.getOrDefault(DbnRecord.MARKET_QUOTE, 0)));
        lines.put("Exchanges' quotes", String.format(Locale.US, "%,d changes from %d exchanges: %s", records.getOrDefault(DbnRecord.VENUE_QUOTE, 0), venuesSeen.size(),
                String.join(" ", venuesSeen)));
        lines.put("They agree", compared == 0 ? "not known, no quotes" : String.format(Locale.US, "bid %.1f%% and ask %.1f%% of the time",
                100.0 * sameBid / compared, 100.0 * sameAsk / compared));
        lines.put("Busiest second", String.format(Locale.US, "%,d records", perSecond.values().stream().mapToInt(n -> n).max().orElse(0)));
        lines.put("Delay of trades", delays(tradeDelays));
        lines.put("Delay of quotes", delays(quoteDelays));
        lines.put("Halts that day", marketStatus.isEmpty() ? "none" : marketStatus.size() + " messages");
        StringBuilder text = new StringBuilder();
        lines.forEach((name, value) -> text.append(String.format("%-22s%s%n", name, value)));
        list(text, "Trading status, whole market", marketStatus);
        list(text, "Trading status, single exchanges", venueStatus);
        list(text, "Range for a reopening", ranges);
        return text.toString();
    }

    private static void list(StringBuilder text, String title, List<String> lines) {
        if (!lines.isEmpty()) {
            text.append(String.format("%n%s%n", title));
            lines.stream().limit(MOST_LINES).forEach(l -> text.append(String.format("  %s%n", l)));
            if (lines.size() > MOST_LINES) {
                text.append(String.format("  and %d more%n", lines.size() - MOST_LINES));
            }
        }
    }

    /** From the exchange to Databento. The way to this computer comes on top. */
    private static String delays(List<Long> nanos) {
        if (nanos.isEmpty()) {
            return "not known";
        }
        long[] sorted = nanos.stream().mapToLong(n -> n).toArray();
        Arrays.sort(sorted);
        return String.format(Locale.US, "%.2f ms in the middle, %.2f ms for the slowest 1%%", sorted[sorted.length / 2] / 1e6, sorted[(int) (sorted.length * 0.99)] / 1e6);
    }
}
