package com.heuzey.genesis.measure;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;

/** Writes a measurement as a Markdown section. */
final class Report {

    static final ZoneId MARKET = ZoneId.of("America/New_York");
    private static final DateTimeFormatter TITLE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US);

    private Report() {
    }

    static String markdown(Measurement m) {
        ZonedDateTime start = m.started.atZone(MARKET);
        double seconds = m.elapsed.toNanos() / 1e9;
        StringBuilder b = new StringBuilder();
        b.append("\n### ").append(m.symbol).append(", ").append(sessionAt(start.toLocalTime())).append(", ")
                .append(TITLE.format(start)).append(" ET\n\n");
        b.append(format("Measured for %.1f minutes. Gaps and delays are in milliseconds.\n\n", seconds / 60));
        b.append("| Feed | Updates | Per second | Gap p50 | Gap p99 | Gap max | Delay p50 | Delay p99 | Delay max |\n");
        b.append("|---|---|---|---|---|---|---|---|---|\n");
        for (FeedStats f : m.feeds.values()) {
            b.append("| ").append(f.name).append(" | ").append(f.updates()).append(" | ")
                    .append(seconds > 0 ? format("%.2f", f.updates() / seconds) : "-");
            columns(b, f.gapMicros);
            columns(b, f.delayMicros);
            b.append(" |\n");
        }
        if (!m.books.bids.isEmpty()) {
            b.append("\n| Book | Bid levels (min / median / max) | Ask levels (min / median / max) | Smallest size | All sizes multiples of 100 |\n");
            b.append("|---|---|---|---|---|\n");
            m.books.bids.forEach((service, bid) -> {
                BookStats.Side ask = m.books.asks.get(service);
                long smallest = Math.min(bid.smallestSize, ask.smallestSize);
                b.append("| ").append(service).append(" | ").append(levels(bid.levels)).append(" | ").append(levels(ask.levels))
                        .append(" | ").append(smallest == Long.MAX_VALUE ? "-" : smallest)
                        .append(" | ").append(smallest == Long.MAX_VALUE ? "-" : bid.allMultiplesOf100 && ask.allMultiplesOf100 ? "yes" : "no")
                        .append(" |\n");
            });
            BookStats k = m.books;
            b.append(format("\n**Same venue at the same price in both books:** %d of %d comparisons, %d of them with an identical size. Venues: %s.\n",
                    k.updatesWithOverlap, k.updatesWithBothBooks, k.updatesWithSameSizeOverlap,
                    k.sharedVenues.isEmpty() ? "none" : String.join(", ", k.sharedVenues)));
        }
        if (!m.borrow.isEmpty()) {
            b.append("\n**Borrow fields:** ");
            String separator = "";
            for (Map.Entry<String, String> e : m.borrow.entrySet()) {
                b.append(separator).append(e.getKey()).append(" (").append(Measurement.BORROW_FIELDS.get(e.getKey()))
                        .append(") = `").append(e.getValue()).append('`');
                separator = ", ";
            }
            b.append(".\n");
        }
        if (!m.sessionHours.isEmpty()) {
            b.append("\n**Session times from Schwab:** ").append(String.join("; ", m.sessionHours)).append(".\n");
        }
        if (!m.notes.isEmpty()) {
            b.append("\n**Notes:**\n\n");
            m.notes.forEach(n -> b.append("- ").append(n).append('\n'));
        }
        return b.toString();
    }

    /** By the clock only, using PLAN.md section 5. Holidays and early closes are not considered. */
    static String sessionAt(LocalTime t) {
        if (t.isBefore(LocalTime.of(7, 0)) || !t.isBefore(LocalTime.of(20, 0))) {
            return "closed";
        }
        if (t.isBefore(LocalTime.of(9, 25))) {
            return "pre-market";
        }
        if (t.isBefore(LocalTime.of(9, 30))) {
            return "session gap";
        }
        if (t.isBefore(LocalTime.of(16, 0))) {
            return "regular hours";
        }
        return t.isBefore(LocalTime.of(16, 5)) ? "session gap" : "after-hours";
    }

    private static void columns(StringBuilder b, Distribution d) {
        for (double p : new double[]{50, 99, 100}) {
            b.append(" | ").append(d.size() == 0 ? "-" : format("%.1f", d.percentile(p) / 1000.0));
        }
    }

    private static String levels(Distribution d) {
        return d.percentile(0) + " / " + d.percentile(50) + " / " + d.percentile(100);
    }

    private static String format(String pattern, Object... args) {
        return String.format(Locale.US, pattern, args);
    }
}
