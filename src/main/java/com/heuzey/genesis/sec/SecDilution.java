package com.heuzey.genesis.sec;

import com.heuzey.genesis.facts.Dilution;
import com.heuzey.genesis.facts.Dilution.Reason;
import com.heuzey.genesis.facts.Dilution.Weight;
import com.heuzey.genesis.facts.StockFacts;
import com.heuzey.genesis.feed.FeedInfo;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Looks for signs of dilution in what a company filed: offerings, shares that are registered for one, and little cash. The
 * text of the filings is not read, so it cannot tell how large an offering is or whether a registration is used up.
 */
public final class SecDilution implements StockFacts.Source<Dilution> {

    /** Prospectuses of sales that go ahead. The numbers are paragraphs of the SEC's rule 424(b). */
    private static final Set<String> OFFERINGS = Set.of("424B1", "424B4", "424B5");
    /** Mostly changes to a prospectus under which holders sell shares that they got in private. */
    private static final Set<String> RESALES = Set.of("424B3", "424B7");
    private static final Set<String> SALES = Set.of("S-1", "F-1");
    private static final Set<String> SHELVES = Set.of("S-3", "S-3ASR", "F-3", "F-3ASR");
    private static final int RECENT = 30;
    private static final int SALE_PENDS = 90;
    private static final int NOTICE_LASTS = 180;
    /** In years. After that a company has to register again. */
    private static final int SHELF_LASTS = 3;

    /** Less than this is called low, in months. */
    private static final int LOW_CASH = 6;
    /** An older report says nothing about now, in days. */
    private static final int OLD_REPORT = 250;
    private static final double DAYS_IN_MONTH = 30.44;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US);

    /** What companies call their cash. The second one includes what they may not spend, so it only counts without the first. */
    private static final List<String> CASH = List.of("CashAndCashEquivalentsAtCarryingValue", "CashCashEquivalentsRestrictedCashAndRestrictedCashEquivalents");
    private static final String BUSINESS = "NetCashProvidedByUsedInOperatingActivities";

    /** @param reason null if the cash is not low, or not known */
    private record Cash(LocalDate readOn, Reason reason) {
    }

    private final SecRest rest;
    private final Clock clock;
    /** Companies report it four times a year, so once a day is enough. */
    private final Map<Integer, Cash> cash = new ConcurrentHashMap<>();

    public SecDilution(SecRest rest, Clock clock) {
        this.rest = rest;
        this.clock = clock;
    }

    @Override
    public Dilution read(String symbol) throws IOException, InterruptedException {
        Integer company = rest.company(symbol);
        if (company == null) {
            return null;
        }
        LocalDate today = LocalDate.ofInstant(clock.instant(), FeedInfo.MARKET);
        List<Reason> reasons = new ArrayList<>(filed(SecNews.read(rest.filings(SecRest.first(company)).json().path("filings").path("recent")), company, today));
        try {
            Cash known = cash.get(company);
            if (known == null || !known.readOn.equals(today)) {
                known = new Cash(today, lowCash(company, today));
                cash.put(company, known);
            }
            if (known.reason != null) {
                reasons.add(known.reason);
            }
            return new Dilution(reasons);
        } catch (IOException | RuntimeException e) {
            if (reasons.isEmpty()) {
                // It must not look as if all was read and nothing found.
                throw e;
            }
            return new Dilution(reasons, "Its cash could not be read: " + (e.getMessage() == null ? "no answer from the SEC" : e.getMessage()));
        }
    }

    /** One for each kind of sign, with the newest filing of it. */
    static List<Reason> filed(List<Filing> filings, int company, LocalDate today) {
        List<Reason> reasons = new ArrayList<>();
        // The SEC lists the newest first.
        find(filings, today.minusDays(RECENT), OFFERINGS, f -> true, reasons, (f, day) -> new Reason(Weight.HIGH, "OFFERING",
                "Sold shares or other securities, or began to: prospectus (" + f.form() + ") of " + DAY.format(day), day, f.link(company)));
        find(filings, today.minusDays(SALE_PENDS), SALES, f -> true, reasons, (f, day) -> new Reason(Weight.HIGH, "SALE PLANNED",
                "Registered securities for a sale (" + f.form() + ") on " + DAY.format(day) + withdrawn(filings, f), day, f.link(company)));
        find(filings, today.minusDays(RECENT), RESALES, f -> true, reasons, (f, day) -> new Reason(Weight.SOME, "RESALE",
                "Prospectus (" + f.form() + ") of " + DAY.format(day) + ". These are often for holders who sell shares that they got in private", day, f.link(company)));
        find(filings, today.minusYears(SHELF_LASTS), SHELVES, f -> true, reasons, (f, day) -> new Reason(Weight.SOME, "OPEN SHELF",
                "Registered securities that it can sell at any time (" + f.form() + ") on " + DAY.format(day) + ". Nobody says how much of that is left" + withdrawn(filings, f), day, f.link(company)));
        for (Filing f : filings) {
            LocalDate day = day(f);
            if (f.base().equals("8-K") && f.items().contains("3.02") && !day.isBefore(today.minusDays(RECENT))) {
                reasons.add(new Reason(Weight.SOME, "PRIVATE SALE", "Sold shares without registering them (8-K) on " + DAY.format(day), day, f.link(company)));
                break;
            }
        }
        for (Filing f : filings) {
            LocalDate day = day(f);
            if (f.base().equals("8-K") && f.items().contains("3.01") && !day.isBefore(today.minusDays(NOTICE_LASTS))) {
                reasons.add(new Reason(Weight.SOME, "LISTING NOTICE", "Told that it breaks a rule of its exchange, or changes exchange (8-K), on " + DAY.format(day)
                        + ". If the price is too low, a reverse split often follows", day, f.link(company)));
                break;
            }
        }
        return reasons;
    }

    private interface Maker {
        Reason make(Filing f, LocalDate day);
    }

    private static void find(List<Filing> filings, LocalDate since, Set<String> forms, Predicate<Filing> test, List<Reason> to, Maker maker) {
        filings.stream().filter(f -> forms.contains(f.base()) && !day(f).isBefore(since) && test.test(f)).findFirst().ifPresent(f -> to.add(maker.make(f, day(f))));
    }

    /** A withdrawal can be about any earlier registration. Which one is only in its text, so the sign stays. */
    private static String withdrawn(List<Filing> filings, Filing registration) {
        return filings.stream().filter(f -> f.base().equals("RW") && f.time().isAfter(registration.time())).findFirst()
                .map(f -> ". It withdrew a registration (RW) on " + DAY.format(day(f)) + ", which may be this one").orElse("");
    }

    private static LocalDate day(Filing f) {
        return LocalDate.ofInstant(f.time(), FeedInfo.MARKET);
    }

    private Reason lowCash(int company, LocalDate today) throws IOException, InterruptedException {
        JsonNode has = null;
        for (String tag : CASH) {
            // A company that took another name for it has the old one only in old reports.
            if (has == null || isOld(has, today)) {
                JsonNode other = newest(rest.reported(company, tag));
                has = has == null || other != null && end(other).isAfter(end(has)) ? other : has;
            }
        }
        return has == null ? null : lowCash(has, newest(rest.reported(company, BUSINESS)), today);
    }

    /**
     * @param has  the newest cash, or null
     * @param made the newest cash from the business, which covers the time since the year of the company began, or null
     */
    static Reason lowCash(JsonNode has, JsonNode made, LocalDate today) {
        if (has == null || made == null || !made.has("start")) {
            return null;
        }
        LocalDate end = end(has);
        LocalDate until = end(made);
        long days = ChronoUnit.DAYS.between(LocalDate.parse(made.path("start").asString()), until) + 1;
        BigDecimal used = made.path("val").decimalValue().negate();
        if (isOld(has, today) || isOld(made, today) || days < DAYS_IN_MONTH || used.signum() <= 0) {
            return null;
        }
        double perMonth = used.doubleValue() / (days / DAYS_IN_MONTH);
        double months = has.path("val").decimalValue().doubleValue() / perMonth;
        if (months >= LOW_CASH) {
            return null;
        }
        return new Reason(Weight.SOME, "LOW CASH", "Had " + dollars(has.path("val").decimalValue()) + " in cash on " + DAY.format(end) + ", and its business used about "
                + dollars(BigDecimal.valueOf(perMonth)) + " a month. That lasts for " + (months < 1 ? "less than a month" : "about " + Math.round(months) + (Math.round(months) == 1 ? " month" : " months"))
                + ". It may have raised money since then", end, null);
    }

    private static LocalDate end(JsonNode number) {
        return LocalDate.parse(number.path("end").asString());
    }

    private static boolean isOld(JsonNode number, LocalDate today) {
        return end(number).isBefore(today.minusDays(OLD_REPORT));
    }

    /** The number with the latest end. If several have it, the one that covers the longest time, and of those the one filed last. */
    static JsonNode newest(JsonNode concept) {
        JsonNode best = null;
        if (concept != null) {
            for (JsonNode n : concept.path("units").path("USD")) {
                if (best == null || order(n).compareTo(order(best)) > 0) {
                    best = n;
                }
            }
        }
        return best;
    }

    /** Dates are written so that later ones come later in the alphabet. */
    private static String order(JsonNode n) {
        String start = n.path("start").asString("");
        long days = start.isEmpty() ? 0 : ChronoUnit.DAYS.between(LocalDate.parse(start), LocalDate.parse(n.path("end").asString()));
        return n.path("end").asString("") + String.format("%06d", days) + n.path("filed").asString("");
    }

    private static String dollars(BigDecimal n) {
        boolean isLarge = n.abs().compareTo(BigDecimal.valueOf(999_500)) >= 0;
        return "$" + n.divide(BigDecimal.valueOf(isLarge ? 1_000_000 : 1_000), isLarge ? 1 : 0, RoundingMode.HALF_UP).toPlainString() + (isLarge ? " million" : ",000");
    }
}
