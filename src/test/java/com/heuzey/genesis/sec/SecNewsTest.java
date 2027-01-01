package com.heuzey.genesis.sec;

import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.NewsList;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.GZIPOutputStream;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** Filings from a fake SEC. */
class SecNewsTest {

    private static final String LIST = "/submissions/CIK0000000042.json";

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final Map<String, String> pages = new ConcurrentHashMap<>(Map.of("/files/company_tickers.json",
            "{\"0\":{\"cik_str\":42,\"ticker\":\"TEST\",\"title\":\"Test Co\"},\"1\":{\"cik_str\":42,\"ticker\":\"TEST-B\",\"title\":\"Test Co\"}}"));
    private final List<String> asked = new CopyOnWriteArrayList<>();
    private final Set<String> names = ConcurrentHashMap.newKeySet();
    private volatile int status = 200;
    private FakeHttp http;
    private SecRest rest;

    @BeforeEach
    void start() throws Exception {
        http = new FakeHttp("/", x -> {
            asked.add(x.getRequestURI().getPath());
            names.add(x.getRequestHeaders().getFirst("User-Agent"));
            String page = pages.get(x.getRequestURI().getPath());
            if (status != 200 || page == null) {
                FakeHttp.answer(x, status == 200 ? 404 : status, "<html>");
                return;
            }
            // As the SEC does.
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
                out.write(page.getBytes(StandardCharsets.UTF_8));
            }
            x.getResponseHeaders().set("Content-Encoding", "gzip");
            x.sendResponseHeaders(200, packed.size());
            x.getResponseBody().write(packed.toByteArray());
            x.close();
        });
        rest = new SecRest(HttpClient.newHttpClient(), http.uri(), http.uri(), secrets);
        secrets.write(SecRest.CONTACT, "someone@example.com");
    }

    @AfterEach
    void stop() {
        http.close();
    }

    /** @param filings each one as number, time, form, items and document */
    private static String columns(List<String[]> filings) {
        String[] names = {"accessionNumber", "acceptanceDateTime", "form", "items", "primaryDocument"};
        List<String> columns = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            int column = i;
            columns.add("\"" + names[i] + "\":[" + String.join(",", filings.stream().map(f -> "\"" + f[column] + "\"").toList()) + "]");
        }
        return "{" + String.join(",", columns) + "}";
    }

    private static String company(List<String[]> filings, String... older) {
        return "{\"name\":\"Test Co\",\"filings\":{\"recent\":" + columns(filings) + ",\"files\":["
                + String.join(",", List.of(older).stream().map(f -> "{\"name\":\"" + f + "\"}").toList()) + "]}}";
    }

    private static String[] filing(int number, String time, String form, String items) {
        return new String[]{"0000000042-26-%06d".formatted(number), time, form, items, "doc" + number + ".htm"};
    }

    private static List<String> titles(NewsList list, Set<Kind> kinds) {
        return list.newestFirst(kinds).stream().map(Headline::title).toList();
    }

    @Test
    void filingsComeWithNewOnesAndOlderOnes() throws Exception {
        List<String[]> filings = new ArrayList<>(List.<String[]>of(filing(3, "2026-01-05T21:30:00.000Z", "8-K", "2.02,9.01"), filing(2, "2025-12-01T23:30:00.000Z", "4", "")));
        pages.put(LIST, company(filings, "older-1.json", "older-2.json"));
        pages.put("/submissions/older-1.json", columns(List.<String[]>of(filing(1, "2020-01-02T12:00:00.000Z", "10-K", ""))));
        pages.put("/submissions/older-2.json", columns(List.<String[]>of(filing(0, "2010-01-02T12:00:00.000Z", "10-K405", ""))));
        NewsList list = new NewsList();
        NewsList second = new NewsList();
        try (SecNews news = new SecNews(rest, Duration.ofMillis(20))) {
            news.subscribe("TEST/B", list);
            until("the first answer", () -> list.newestFirst(Kind.ALL).size() == 2 && list.state().status() == Status.LIVE);
            assertEquals(Status.LIVE, news.connection().status());
            assertEquals(List.of("Results (8-K)"), titles(list, Set.of(Kind.FILING)));
            assertEquals(List.of("Insider trade (Form 4)"), titles(list, Set.of(Kind.MINOR)));
            filings.addFirst(filing(4, "2026-01-06T12:00:00.000Z", "SCHEDULE 13D/A", ""));
            pages.put(LIST, company(filings, "older-1.json", "older-2.json"));
            until("a new one", () -> titles(list, Kind.ALL).getFirst().equals("Stake above 5%, active owner (SCHEDULE 13D, corrected)"));
            news.more("TEST/B", Set.of(Kind.ARTICLE));
            assertEquals(Set.of(Kind.FILING, Kind.MINOR), list.ending(Kind.ALL));
            news.more("TEST/B", list.ending(Kind.ALL));
            until("older ones", () -> titles(list, Kind.ALL).getLast().equals("Annual report (10-K)"));
            news.more("TEST/B", Kind.ALL);
            until("the oldest ones", () -> titles(list, Kind.ALL).getLast().equals("Filing (10-K405)"));
            assertEquals(Set.of(), list.ending(Kind.ALL));
            news.more("TEST/B", Kind.ALL);
            news.subscribe("TEST/B", second);
            assertEquals(5, second.newestFirst(Kind.ALL).size());
            assertEquals(Set.of(), second.ending(Kind.ALL));
            int now = asked.size();
            until("another round", () -> asked.size() > now + 2);
            assertEquals(1, Collections.frequency(asked, "/files/company_tickers.json"));
            assertEquals(1, Collections.frequency(asked, "/submissions/older-1.json"));
            assertEquals(1, Collections.frequency(asked, "/submissions/older-2.json"));
            assertEquals(Set.of("Genesis someone@example.com"), names);
        }
    }

    @Test
    void nothingIsAskedWithoutAnAddress() throws Exception {
        secrets.values.clear();
        pages.put(LIST, company(List.of()));
        NewsList list = new NewsList();
        try (SecNews news = new SecNews(rest, Duration.ofMillis(20))) {
            news.subscribe("TEST", list);
            until("the hint", () -> list.state().status() == Status.LIVE);
            assertEquals("SEC filings need a contact email. Add it in Connections", list.state().detail());
            assertEquals(List.of(), asked);
            int reads = secrets.reads.get();
            Thread.sleep(80);
            assertEquals(reads, secrets.reads.get(), "each look in the Keychain starts a program");
            secrets.write(SecRest.CONTACT, "someone@example.com");
            news.retry();
            until("filings with it", () -> list.state().status() == Status.LIVE);
        }
    }

    @Test
    void aRefusalIsLeftAloneForAWhile() throws Exception {
        for (int code : new int[]{403, 429}) {
            status = code;
            asked.clear();
            // As when the user saves the address again. Until then a refusal counts for everyone who asks the SEC.
            rest.forget();
            NewsList list = new NewsList();
            try (SecNews news = new SecNews(rest, Duration.ofMillis(20))) {
                news.subscribe("TEST", list);
                until("trouble", () -> list.state().status() == (code == 403 ? Status.FAILED : Status.RECONNECTING));
                assertEquals(code == 403 ? "The SEC refused the request. Check the contact email in Connections" : "The SEC answered HTTP 429", list.state().detail());
                Thread.sleep(80);
                assertEquals(1, asked.size());
            }
        }
    }

    @Test
    void anUnknownSymbolHasNoFilings() throws Exception {
        NewsList list = new NewsList();
        try (SecNews news = new SecNews(rest, Duration.ofMillis(20))) {
            news.subscribe("FUND", list);
            until("the answer", () -> list.state().status() == Status.LIVE);
            assertEquals(List.of(), list.newestFirst(Kind.ALL));
            assertEquals(Set.of(), list.ending(Kind.ALL));
        }
    }

    @Test
    void theNotesOfABankAreLeftOut() throws Exception {
        List<String[]> filings = new ArrayList<>(List.<String[]>of(filing(1, "2026-01-05T21:30:00.000Z", "424B5", "")));
        pages.put(LIST, company(filings));
        try (SecNews news = new SecNews(rest)) {
            assertEquals("Prospectus (424B5)", news.newest("TEST").getFirst().title(), "a company that sells new shares");
            for (int i = 2; i < 400; i++) {
                filings.add(filing(i, "2026-01-05T21:30:00.000Z", i % 9 == 0 ? "FWP" : "424B2", ""));
            }
            filings.add(filing(400, "2026-01-05T21:30:00.000Z", "10-Q", ""));
            pages.put(LIST, company(filings));
            assertEquals(List.of("Quarterly report (10-Q)"), news.newest("TEST").stream().map(Headline::title).toList());
        }
    }

    private static Headline headline(String form, String items, String document) {
        return new Filing("0000000042-26-000007", Instant.EPOCH, form, items, document).headline("TEST", 42);
    }

    @Test
    void saysWhatAFilingIsAbout() {
        assertEquals(new Headline("sec-0000000042-26-000007", Instant.EPOCH, "Change of directors or officers; Investor information (8-K)", "SEC", "", List.of("TEST"),
                URI.create("https://www.sec.gov/Archives/edgar/data/42/000000004226000007/a-b_1.htm"), Kind.FILING), headline("8-K", "5.02,7.01,9.01", "a-b_1.htm"));
        assertEquals("Current report (8-K, corrected)", headline("8-K/A", "9.01", "a.htm").title());
        assertEquals("Planned insider sale (Form 144)", headline("144", "", "x/primary_doc.xml").title());
        assertEquals("https://www.sec.gov/Archives/edgar/data/42/000000004226000007/0000000042-26-000007-index.htm", headline("4", "", "").link().toString());
        assertEquals(headline("4", "", "").link(), headline("4", "", "odd name\".htm").link());
        assertEquals(Kind.MINOR, headline("4/A", "", "a.xml").kind());
        assertEquals(Kind.FILING, headline("S-1", "", "a.htm").kind());
    }
}
