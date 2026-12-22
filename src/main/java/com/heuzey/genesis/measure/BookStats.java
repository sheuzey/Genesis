package com.heuzey.genesis.measure;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Depth details across both books, to settle two VERIFY items in PLAN.md section 4:
 * whether the books overlap, and whether sizes are in shares or round lots.
 */
final class BookStats {

    static final class Side {
        final Distribution levels = new Distribution();
        long smallestSize = Long.MAX_VALUE;
        boolean allMultiplesOf100 = true;
    }

    private record Quote(String side, BigDecimal price, String venue) {
    }

    final Map<String, Side> bids = new HashMap<>();
    final Map<String, Side> asks = new HashMap<>();
    private final Map<String, Map<Quote, Long>> latest = new HashMap<>();
    final Set<String> sharedVenues = new TreeSet<>();
    int updatesWithOverlap;
    int updatesWithSameSizeOverlap;
    int updatesWithBothBooks;

    void record(String service, JsonNode content) {
        Map<Quote, Long> quotes = new HashMap<>();
        readSide("bid", content.path("2"), bids.computeIfAbsent(service, s -> new Side()), quotes);
        readSide("ask", content.path("3"), asks.computeIfAbsent(service, s -> new Side()), quotes);
        latest.put(service, quotes);
        compareBooks();
    }

    private static void readSide(String name, JsonNode levels, Side side, Map<Quote, Long> quotes) {
        side.levels.add(levels.size());
        for (JsonNode level : levels) {
            long size = level.path("1").asLong(0);
            side.smallestSize = Math.min(side.smallestSize, size);
            side.allMultiplesOf100 &= size % 100 == 0;
            BigDecimal price = level.path("0").decimalValue(BigDecimal.ZERO).stripTrailingZeros();
            for (JsonNode venue : level.path("3")) {
                quotes.merge(new Quote(name, price, venue.path("0").asString("?")), venue.path("1").asLong(0), Long::sum);
            }
        }
    }

    private void compareBooks() {
        Map<Quote, Long> nyse = latest.get("NYSE_BOOK");
        Map<Quote, Long> nasdaq = latest.get("NASDAQ_BOOK");
        if (nyse == null || nasdaq == null || nyse.isEmpty() || nasdaq.isEmpty()) {
            return;
        }
        updatesWithBothBooks++;
        Set<Quote> shared = new HashSet<>(nyse.keySet());
        shared.retainAll(nasdaq.keySet());
        if (!shared.isEmpty()) {
            updatesWithOverlap++;
            shared.forEach(q -> sharedVenues.add(q.venue()));
            if (shared.stream().anyMatch(q -> nyse.get(q).equals(nasdaq.get(q)))) {
                updatesWithSameSizeOverlap++;
            }
        }
    }
}
