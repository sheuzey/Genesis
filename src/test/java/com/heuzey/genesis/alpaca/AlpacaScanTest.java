package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.facts.Split;
import com.heuzey.genesis.facts.Splits;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.scanner.ListedStocks;
import com.heuzey.genesis.scanner.Listing;
import com.heuzey.genesis.scanner.Traded;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.IntStream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/** All stocks at once from a fake Alpaca, which packs its answers. */
class AlpacaScanTest {

    private static final LocalDate DAY = LocalDate.of(2026, 1, 5);

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final Map<String, Function<String, String>> answers = new ConcurrentHashMap<>();
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private volatile int status = 200;
    private FakeHttp http;
    private AlpacaSplits splits;
    private AlpacaScan scan;

    @BeforeEach
    void start() throws Exception {
        http = new FakeHttp("/", x -> {
            String query = String.valueOf(x.getRequestURI().getQuery());
            queries.add(x.getRequestURI().getPath() + "?" + query);
            ByteArrayOutputStream packed = new ByteArrayOutputStream();
            try (GZIPOutputStream out = new GZIPOutputStream(packed)) {
                out.write((status == 200 ? answers.getOrDefault(x.getRequestURI().getPath(), q -> "{}").apply(query) : "{\"message\":\"not in your plan\"}").getBytes(StandardCharsets.UTF_8));
            }
            x.getResponseHeaders().set("Content-Encoding", "gzip");
            x.sendResponseHeaders(status, packed.size());
            x.getResponseBody().write(packed.toByteArray());
            x.close();
        });
        http.also("/stocks.txt", x -> FakeHttp.answer(x, 200, "Y|UP|Up Inc. - Common Stock|Q|S|N|100|N||\nY|BRK.B|Berkshire|N||N|100|N||\nY|FRESH|Fresh Inc.|Q|S|N|100|N||\n"));
        HttpClient client = HttpClient.newHttpClient();
        AlpacaRest rest = new AlpacaRest(client, http.uri(), secrets);
        splits = new AlpacaSplits(rest, new TestClock());
        scan = new AlpacaScan(rest, new ListedStocks(client, http.uri().resolve("/stocks.txt")), splits);
        secrets.write(AlpacaStream.KEY_ID, "ALPACAID");
        secrets.write(AlpacaStream.SECRET, "ALPACASECRET");
    }

    @AfterEach
    void stop() {
        http.close();
    }

    private static String bar(String time, String close, long volume) {
        return "{\"t\":\"" + time + "\",\"c\":" + close + ",\"v\":" + volume + "}";
    }

    @Test
    void knowsEachStockFromTheDaysBefore() throws Exception {
        answers.put("/v2/stocks/bars", q -> q.contains("page_token=b=2") ? "{\"bars\":{\"UP\":[" + bar("2026-01-02T05:00:00Z", "2.5", 300) + "," + bar("2026-01-05T05:00:00Z", "9", 99_999)
                + "]},\"next_page_token\":null}" : "{\"bars\":{\"BRK.B\":[" + bar("2026-01-02T05:00:00Z", "500.25", 1_000) + "],\"UP\":[" + bar("2025-12-31T05:00:00Z", "2", 100)
                + "]},\"next_page_token\":\"b=2\"}");
        answers.put("/v1/corporate-actions", q -> "{\"corporate_actions\":{\"reverse_splits\":[{\"symbol\":\"UP\",\"ex_date\":\"2026-01-05\",\"new_rate\":1,\"old_rate\":40},"
                + "{\"symbol\":\"FRESH\",\"ex_date\":\"2026-01-06\",\"new_rate\":1,\"old_rate\":5}]}}");
        Map<String, Listing> all = scan.listings(DAY);
        assertEquals(new Listing("UP", "Up Inc.", 25_000, 200, new Split(DAY, BigDecimal.ONE, BigDecimal.valueOf(40))), all.get("UP"), "today's own candle does not count");
        assertEquals(new Listing("BRK/B", "Berkshire", 5_002_500, 1_000, null), all.get("BRK/B"));
        assertEquals(new Listing("FRESH", "Fresh Inc.", 0, 0, null), all.get("FRESH"));
        String bars = queries.stream().filter(q -> q.startsWith("/v2/stocks/bars")).findFirst().orElseThrow();
        assertTrue(bars.contains("adjustment=split") && bars.contains("timeframe=1Day") && bars.contains("start=2025-12-01T05:00:00Z"), bars);
    }

    private static String snapshot(String trade, String minute, String day) {
        return "{\"latestTrade\":" + trade + ",\"minuteBar\":" + minute + ",\"dailyBar\":" + day + "}";
    }

    private static String trade(String time, String price, String conditions) {
        return "{\"t\":\"" + time + "\",\"p\":" + price + ",\"s\":5,\"c\":[" + conditions + "]}";
    }

    @Test
    void readsPricesAndVolumes() throws Exception {
        String now = "2026-01-05T14:20:00Z";
        String minute = bar("2026-01-05T14:20:00Z", "3.1", 10);
        answers.put("/v2/stocks/snapshots", q -> "{\"UP\":" + snapshot(trade(now, "3.2", "\"@\""), minute, bar("2026-01-05T05:00:00Z", "3.2", 7_000))
                + ",\"ODD\":" + snapshot(trade(now, "9.9", "\"@\",\"I\""), minute, bar("2026-01-05T05:00:00Z", "3.2", 7_000))
                + ",\"EARLY\":" + snapshot(trade(now, "3.2", "\"@\",\"T\""), minute, bar("2026-01-02T05:00:00Z", "2", 50))
                + ",\"OLD\":" + snapshot(trade("2026-01-02T20:00:00Z", "3.2", "\"@\""), minute, bar("2026-01-02T05:00:00Z", "3.2", 7_000)) + ",\"BRK.B\":{},\"NONE\":null}");
        Instant at = Instant.parse(now);
        assertEquals(Map.of("UP", new Traded(32_000, 7_000, at), "ODD", new Traded(31_000, 7_000, at), "EARLY", new Traded(32_000, Traded.UNKNOWN, at)),
                scan.traded(List.of("UP", "ODD", "EARLY", "OLD", "BRK/B", "NONE"), DAY));
        assertTrue(queries.getFirst().contains("BRK.B") && queries.getFirst().contains("feed=sip"), queries.toString());
    }

    @Test
    void aTradeThatWasReportedLateDoesNotProveThatTheStockTrades() throws Exception {
        String now = "2026-01-05T14:20:00Z";
        answers.put("/v2/stocks/snapshots", q -> "{\"UP\":" + snapshot(trade(now, "3.2", "\"@\",\"U\""), bar(now, "3.1", 10), bar("2026-01-05T05:00:00Z", "3.2", 7_000)) + "}");
        Traded t = scan.traded(List.of("UP"), DAY).get("UP");
        assertNull(t.at());
        assertEquals(7_000, t.volume());
    }

    @Test
    void afterAFailureItReadsOnlyWhatIsMissing() throws Exception {
        int[] lists = {0};
        http.also("/counted.txt", x -> {
            lists[0]++;
            FakeHttp.answer(x, 200, "Y|UP|Up Inc. - Common Stock|Q|S|N|100|N||\n");
        });
        HttpClient client = HttpClient.newHttpClient();
        AlpacaScan counted = new AlpacaScan(new AlpacaRest(client, http.uri(), secrets), new ListedStocks(client, http.uri().resolve("/counted.txt")), splits);
        status = 403;
        assertThrows(IOException.class, () -> counted.listings(DAY));
        status = 200;
        assertEquals(Set.of("UP"), counted.listings(DAY).keySet());
        assertEquals(1, lists[0], "the list of all stocks is large");
        counted.listings(DAY.plusDays(1));
        assertEquals(2, lists[0], "each day has its own");
    }

    @Test
    void addsUpTheVolumeBeforeTheOpening() throws Exception {
        answers.put("/v2/stocks/bars", q -> "{\"bars\":{\"UP\":[" + bar("2026-01-05T09:00:00Z", "3", 100) + "," + bar("2026-01-05T10:00:00Z", "3", 250) + "]},\"next_page_token\":null}");
        assertEquals(Map.of("UP", 350L), scan.volumes(List.of("UP", "FRESH"), DAY));
        assertTrue(queries.getFirst().contains("timeframe=1Hour") && queries.getFirst().contains("start=2026-01-05T05:00:00Z"), queries.toString());
    }

    private static String article(int id, String created, String symbols) {
        return "{\"id\":" + id + ",\"headline\":\"Article " + id + "\",\"created_at\":\"" + created + "\",\"updated_at\":\"" + created + "\",\"source\":\"benzinga\",\"symbols\":[" + symbols + "]}";
    }

    @Test
    void aListOfMoversIsNoNews() throws Exception {
        answers.put("/v1beta1/news", q -> "{\"news\":[" + String.join(",", article(3, "2026-01-05T13:00:00Z", "\"UP\",\"B\",\"C\",\"D\",\"E\""), article(1, "2026-01-05T11:00:00Z", "\"UP\""),
                article(2, "2026-01-05T12:00:00Z", "\"UP\",\"OTHER\"")) + "],\"next_page_token\":null}");
        Map<String, Headline> all = scan.news(List.of("UP", "BRK/B"), Instant.parse("2026-01-02T21:00:00Z"));
        assertEquals(List.of("UP"), List.copyOf(all.keySet()));
        assertEquals("Article 2", all.get("UP").title());
    }

    @Test
    void manyStocksGoInSeveralRequests() throws Exception {
        answers.put("/v2/stocks/snapshots", q -> "{}");
        List<String> many = IntStream.range(0, 2_500).mapToObj(i -> "S" + (char) ('A' + i % 26) + (char) ('A' + i / 26 % 26) + (char) ('A' + i / 676)).toList();
        scan.traded(many, DAY);
        assertEquals(3, queries.size());
        status = 403;
        assertEquals("not in your plan", assertThrows(IOException.class, () -> scan.traded(many, DAY)).getMessage().replaceFirst(".*: ", ""));
    }

    @Test
    void knowsTheNextReverseSplitAndTheLast() throws Exception {
        String past = "{\"symbol\":\"UP\",\"ex_date\":\"2025-03-03\",\"new_rate\":1,\"old_rate\":10},{\"symbol\":\"UP\",\"ex_date\":\"2024-03-04\",\"new_rate\":1,\"old_rate\":25}";
        answers.put("/v1/corporate-actions", q -> "{\"corporate_actions\":{\"reverse_splits\":[" + past + "]}}");
        Splits known = splits.read("UP");
        assertEquals("1:10", known.last(DAY).label());
        assertTrue(known.last(DAY).isReverse());
        assertNull(known.next(DAY));
        answers.put("/v1/corporate-actions", q -> "{\"corporate_actions\":{\"reverse_splits\":[{\"symbol\":\"UP\",\"ex_date\":\"2026-01-12\",\"new_rate\":1,\"old_rate\":7.5}," + past + "]}}");
        known = splits.read("UP");
        assertEquals("1:7.5", known.next(DAY).label());
        assertEquals("1:10", known.last(DAY).label(), "one that is announced does not hide it");
        assertEquals("1:7.5", known.last(LocalDate.of(2026, 1, 12)).label(), "its day has come");
        assertNull(known.between(LocalDate.of(2025, 3, 3), DAY));
        assertEquals("1:10", known.between(LocalDate.of(2025, 3, 2), DAY).label());
        assertEquals("1:25", known.between(LocalDate.of(2024, 1, 1), LocalDate.of(2025, 1, 1)).label());
        answers.put("/v1/corporate-actions", q -> "{\"corporate_actions\":{}}");
        assertNull(splits.read("UP"));
        assertTrue(queries.getLast().contains("symbols=UP") && queries.getLast().contains("end=2026-03-06"), queries.toString());
    }
}
