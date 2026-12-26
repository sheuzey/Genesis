package com.heuzey.genesis.sec;

import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.WebNews;
import com.heuzey.genesis.secrets.SecretStore;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;

/** What companies file with the SEC, as headlines that link to the documents. The first answer covers a year or more. */
public final class SecNews extends WebNews {

    private static final Duration EVERY = Duration.ofSeconds(30);
    /** The answer is the whole list each time, and for a bank half a megabyte. So large ones are due less often. */
    private static final int BYTES_PER_SECOND = 3_000;
    /** With more in one answer they are notes that a bank sells all day. */
    private static final int MOST_PROSPECTUSES = 200;

    private final class Company implements Source {
        private final String symbol;
        /** Files with older filings, newest first. Null before the first answer. */
        private Deque<String> older;
        private long due = System.nanoTime();
        private int number;

        Company(String symbol) {
            this.symbol = symbol;
        }

        @Override
        public Batch refresh() throws IOException, InterruptedException {
            if (System.nanoTime() - due < 0) {
                return Batch.NOTHING;
            }
            Integer known = rest.company(symbol);
            if (known == null) {
                // Such as a fund.
                return new Batch(List.of(), Instant.MIN);
            }
            number = known;
            SecRest.Answer answer = rest.filings(SecRest.first(number));
            due = System.nanoTime() + answer.size() * 1_000_000_000L / BYTES_PER_SECOND;
            JsonNode all = answer.json().path("filings");
            List<Filing> recent = read(all.path("recent"));
            if (older != null) {
                return new Batch(headlines(recent), null);
            }
            older = new ArrayDeque<>();
            all.path("files").forEach(f -> older.add(f.path("name").asString("")));
            return new Batch(headlines(recent), since(recent));
        }

        @Override
        public Batch more() throws IOException, InterruptedException {
            if (older == null || older.isEmpty()) {
                return Batch.NOTHING;
            }
            List<Filing> filings = read(rest.filings(older.getFirst()).json());
            older.removeFirst();
            return new Batch(headlines(filings), since(filings));
        }

        private Instant since(List<Filing> filings) {
            return older.isEmpty() ? Instant.MIN : filings.stream().map(Filing::time).min(Instant::compareTo).orElse(null);
        }

        private List<Headline> headlines(List<Filing> filings) {
            boolean notes = filings.stream().filter(Filing::isProspectus).count() > MOST_PROSPECTUSES;
            return filings.stream().filter(f -> !notes || !f.isProspectus()).map(f -> f.headline(symbol, number)).toList();
        }
    }

    private final SecRest rest;

    public SecNews(SecRest rest) {
        this(rest, EVERY);
    }

    SecNews(SecRest rest, Duration every) {
        super("sec-news", Set.of(Kind.FILING, Kind.MINOR), every);
        this.rest = rest;
    }

    /** All that the first answer has. */
    public List<Headline> newest(String symbol) throws IOException, InterruptedException {
        return source(symbol).refresh().headlines();
    }

    @Override
    protected Source source(String symbol) {
        return new Company(symbol);
    }

    @Override
    protected boolean isPermanent(Exception e) {
        return e instanceof SecretStore.Missing || e instanceof SecRest.Refused r && r.permanent();
    }

    @Override
    protected boolean isUnused(Exception e) {
        return e instanceof SecretStore.Missing;
    }

    @Override
    protected Duration pause(Exception e) {
        return e instanceof SecRest.Refused r && r.needsRest() ? Duration.ofMinutes(10) : super.pause(e);
    }

    /** The SEC sends one list for each property, all in the same order. */
    static List<Filing> read(JsonNode columns) {
        List<Filing> filings = new ArrayList<>();
        JsonNode numbers = columns.path("accessionNumber");
        for (int i = 0; i < numbers.size(); i++) {
            try {
                filings.add(new Filing(numbers.path(i).asString(""), Instant.parse(columns.path("acceptanceDateTime").path(i).asString("")),
                        columns.path("form").path(i).asString("").strip(), columns.path("items").path(i).asString(""),
                        columns.path("primaryDocument").path(i).asString("")));
            } catch (DateTimeParseException e) {
                // Without a time it has no place in the list.
            }
        }
        return filings;
    }
}
