package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.facts.StockFacts;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.ShareClass;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Splits, also those that are announced, from Alpaca's list of what companies do with their shares. */
public final class AlpacaSplits implements StockFacts.Source<Split> {

    private static final String BEGINNING = "2016-01-01";
    /** How far ahead to look, in days. */
    private static final int AHEAD = 60;

    private final AlpacaRest rest;
    private final Clock clock;

    public AlpacaSplits(AlpacaRest rest, Clock clock) {
        this.rest = rest;
        this.clock = clock;
    }

    /** The next reverse split if one is announced, or else the last one. */
    @Override
    public Split read(String symbol) throws IOException, InterruptedException {
        LocalDate today = LocalDate.ofInstant(clock.instant(), FeedInfo.MARKET);
        List<Split> all = new ArrayList<>();
        for (JsonNode n : get("reverse_split", BEGINNING, today.plusDays(AHEAD), "&symbols=" + AlpacaRest.symbol(symbol)).path("reverse_splits")) {
            add(n, all);
        }
        return all.stream().filter(s -> s.date().isAfter(today)).min(Comparator.comparing(Split::date))
                .orElseGet(() -> all.stream().max(Comparator.comparing(Split::date)).orElse(null));
    }

    /** All that take effect on this day, by symbol. */
    Map<String, Split> on(LocalDate day) throws IOException, InterruptedException {
        Map<String, Split> all = new HashMap<>();
        JsonNode kinds = get("reverse_split,forward_split", day.toString(), day, "");
        for (String kind : List.of("reverse_splits", "forward_splits")) {
            for (JsonNode n : kinds.path(kind)) {
                List<Split> one = new ArrayList<>();
                add(n, one);
                one.stream().filter(s -> s.date().equals(day)).forEach(s -> all.put(ShareClass.withSlash(n.path("symbol").asString("")), s));
            }
        }
        return all;
    }

    private JsonNode get(String types, String start, LocalDate end, String more) throws IOException, InterruptedException {
        return rest.get("/v1/corporate-actions?types=" + types + "&start=" + start + "&end=" + end + "&limit=1000&sort=desc" + more, "splits").path("corporate_actions");
    }

    private static void add(JsonNode n, List<Split> to) {
        try {
            LocalDate date = LocalDate.parse(n.path("ex_date").asString(""));
            if (n.path("new_rate").isNumber() && n.path("old_rate").isNumber()) {
                to.add(new Split(date, n.path("new_rate").decimalValue(), n.path("old_rate").decimalValue()));
            }
        } catch (DateTimeParseException e) {
            // Without a date it says nothing.
        }
    }
}
