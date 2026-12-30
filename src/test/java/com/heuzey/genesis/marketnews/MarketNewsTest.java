package com.heuzey.genesis.marketnews;

import com.heuzey.genesis.feed.FeedEvent.Status;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;
import com.heuzey.genesis.feed.NewsList;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.FakeWebSocketServer.Connection;
import com.heuzey.genesis.testing.FakeWebSocketServer;
import com.heuzey.genesis.testing.MemorySecretStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static com.heuzey.genesis.testing.Wait.until;
import static org.junit.jupiter.api.Assertions.*;

/** Press releases and articles from a fake MarketNewsAPI. */
class MarketNewsTest {

    private static final String KEY = "mna-test-key";

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final List<String> queries = new CopyOnWriteArrayList<>();
    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<Connection> open = new CopyOnWriteArrayList<>();
    private volatile Function<String, String> answer = q -> page(null);
    private volatile String refusal;
    private volatile int refuseWith;
    private FakeHttp http;
    private FakeWebSocketServer server;
    private MarketNews news;

    @BeforeEach
    void start() throws Exception {
        http = new FakeHttp("/v1/news", x -> {
            String query = x.getRequestURI().getQuery();
            queries.add(query);
            boolean known = ("Bearer " + KEY).equals(x.getRequestHeaders().getFirst("Authorization"));
            FakeHttp.answer(x, !known ? 401 : refusal != null ? 429 : 200, refusal != null ? "{\"error\":{\"code\":\"" + refusal + "\"}}" : answer.apply(query));
        });
        server = new FakeWebSocketServer(new FakeWebSocketServer.Script() {
            @Override
            public void connected(Connection c, String head) {
                requests.add(head.lines().findFirst().orElseThrow());
            }

            @Override
            public void received(Connection c, String text) throws Exception {
                JsonNode r = Json.MAPPER.readTree(text);
                String action = r.path("action").asString("");
                if (action.equals("auth")) {
                    if (refuseWith != 0 || !r.path("api_key").asString("").equals(KEY)) {
                        c.close(refuseWith != 0 ? refuseWith : 4001);
                        return;
                    }
                    c.send("{\"type\":\"welcome\",\"stream\":\"immediate\"}");
                    open.add(c);
                } else {
                    requests.add(action + " " + r.path("channels").path(0).asString(""));
                    c.send("{\"type\":\"" + action + "d\",\"total\":1}");
                }
            }
        });
        secrets.write(MarketNewsRest.KEY, KEY);
        HttpClient client = HttpClient.newHttpClient();
        news = new MarketNews(client, server.uri("/v1/stream"), new MarketNewsRest(client, http.uri(), secrets), Duration.ofMillis(20));
    }

    @AfterEach
    void stop() throws Exception {
        news.close();
        http.close();
        server.close();
    }

    private static String article(int id, String time, String more) {
        return "{\"id\":\"art_" + id + "\",\"title\":\"Article " + id + "\",\"url\":\"https://example.com/" + id + "\",\"source\":{\"name\":\"Business Wire\"},"
                + "\"published_at\":\"" + time + "\",\"type\":\"press_release\",\"tickers\":[\"TEST\"]" + more + "}";
    }

    private static String page(String next, String... articles) {
        return "{\"data\":[" + String.join(",", articles) + "],\"meta\":{\"next_cursor\":" + (next == null ? "null" : "\"" + next + "\"") + "}}";
    }

    private static String pushed(String article) {
        return "{\"type\":\"article\",\"matched\":[\"ticker:TEST\"],\"data\":" + article + "}";
    }

    private static List<String> titles(NewsList list) {
        return list.newestFirst(Kind.ALL).stream().map(Headline::title).toList();
    }

    @Test
    void newOnesArePushedAndTheArchiveIsRarelyAsked() throws Exception {
        answer = q -> q.contains("cursor=older=") ? page(null, article(1, "2001-06-01T12:00:00Z", "")) : q.contains("from=")
                ? page(null, article(4, "2026-01-05T15:10:00Z", ""), article(3, "2026-01-05T15:05:00Z", ""))
                : page("older=", article(2, "2026-01-05T15:00:00Z", ""));
        NewsList list = new NewsList();
        news.subscribe("TEST", list);
        until("the first page", () -> list.state().status() == Status.LIVE);
        assertEquals(List.of("Article 2"), titles(list));
        assertEquals(List.of("GET /v1/stream HTTP/1.1", "subscribe ticker:TEST"), requests, "the key is not in the address");
        assertEquals(List.of("tickers=TEST&type=news,press_release&limit=100&sort=published_desc"), queries);
        open.getFirst().send("{\"type\":\"heartbeat\"}");
        open.getFirst().send(pushed(article(3, "2026-01-05T15:05:00Z", ",\"body\":null,\"snippet\":\"Start\"")));
        until("a new one", () -> titles(list).equals(List.of("Article 3", "Article 2")));
        open.getFirst().send(pushed(article(3, "2026-01-05T15:05:00Z", ",\"body\":\"All of it\",\"snippet\":\"Start\"")));
        until("its text", () -> list.newestFirst(Kind.ALL).getFirst().story().equals("All of it"));
        assertEquals(1, queries.size());

        news.more("TEST", Set.of(Kind.RELEASE));
        until("the older ones", () -> titles(list).size() == 3);
        news.more("TEST", Kind.ALL);

        open.getFirst().drop();
        until("what came meanwhile", () -> titles(list).size() == 4);
        assertEquals("tickers=TEST&type=news,press_release&limit=100&sort=published_asc&from=2026-01-05T14:00:00Z", queries.getLast());
        assertEquals(3, queries.size());
        assertEquals("All of it", list.newestFirst(Kind.ALL).get(1).story(), "the copy without the text does not replace it");
        until("no more trouble", () -> list.state().status() == Status.LIVE);

        news.unsubscribe(list);
        until("the end", () -> requests.getLast().equals("unsubscribe ticker:TEST"));
    }

    @Test
    void withoutAKeyNothingIsAskedAndThereIsOnlyAHint() throws Exception {
        secrets.values.clear();
        NewsList list = new NewsList();
        news.subscribe("TEST", list);
        until("the hint", () -> list.state().status() == Status.LIVE);
        assertEquals("Press releases need a MarketNewsAPI key. Add it in Connections", list.state().detail());
        secrets.write(MarketNewsRest.KEY, KEY);
        answer = q -> page(null, article(2, "2026-01-05T15:00:00Z", ""));
        assertEquals(List.of(), requests);
        assertEquals(List.of(), queries);
        news.retry();
        until("the news", () -> titles(list).size() == 1 && list.state().detail().isEmpty());
        until("the connection", () -> news.connection().status() == Status.LIVE);
    }

    @Test
    void aWrongKeyIsSaidOnceAndNotTriedAgain() throws Exception {
        secrets.write(MarketNewsRest.KEY, "other");
        NewsList list = new NewsList();
        news.subscribe("TEST", list);
        until("the reason", () -> list.state().status() == Status.FAILED);
        assertEquals("MarketNewsAPI does not know this key", list.state().detail());
        Thread.sleep(150);
        assertEquals(1, requests.size());
        assertEquals(1, queries.size());
    }

    @Test
    void aPlanWithoutTheStreamStillHasTheArchive() throws Exception {
        refuseWith = 4003;
        answer = q -> page(null, article(2, "2026-01-05T15:00:00Z", ""));
        NewsList list = new NewsList();
        news.subscribe("TEST", list);
        until("the reason", () -> list.state().status() == Status.FAILED);
        assertEquals("This MarketNewsAPI plan has no live news. The trial and Pro have it", list.state().detail());
        assertEquals(List.of("Article 2"), titles(list));
    }

    @Test
    void theLimitsOfTheTrialAreSaid() throws Exception {
        NewsList list = new NewsList();
        news.subscribe("TEST", list);
        until("live", () -> list.state().status() == Status.LIVE);
        open.getFirst().send("{\"type\":\"error\",\"code\":\"ws_daily_limit\"}");
        until("the live news is used up", () -> list.state().status() == Status.FAILED);
        assertEquals("MarketNewsAPI's live news for today is used up. It goes on at midnight UTC", list.state().detail());
        open.getFirst().send(pushed(article(3, "2026-01-06T00:05:00Z", "")));
        until("the next day", () -> list.state().status() == Status.LIVE && titles(list).size() == 1);

        refusal = "daily_limit_reached";
        NewsList other = new NewsList();
        news.subscribe("OTHER", other);
        until("the requests are used up", () -> other.state().status() == Status.FAILED);
        assertEquals("MarketNewsAPI's requests for today are used up. The live news goes on", other.state().detail());
        open.getFirst().send(pushed(article(5, "2026-01-06T00:06:00Z", "").replace("TEST", "OTHER")));
        until("live news", () -> titles(other).equals(List.of("Article 5")));
    }

    private static Headline read(String more) {
        return MarketNews.headline(Json.MAPPER.readTree(article(7, "2026-01-05T15:00:00Z", more)), "TEST");
    }

    @Test
    void readsAnArticle() {
        String texts = ",\"body\":\"The whole text\",\"summary\":\"In short\",\"snippet\":\"Start\"";
        assertEquals(new Headline("market-art_7", Instant.parse("2026-01-05T15:00:00Z"), "Article 7", "Business Wire", "The whole text", List.of("TEST"),
                URI.create("https://example.com/7"), Kind.RELEASE), read(texts));
        Headline article = read(texts + ",\"type\":\"news\"");
        assertEquals(Kind.ARTICLE, article.kind());
        assertEquals("In short", article.story(), "their terms do not allow the text of an article");
        assertEquals("Start", read(",\"type\":\"news\",\"body\":\"The whole text\",\"summary\":null,\"snippet\":\"Start\"").story());
        assertNull(read(",\"type\":\"legal\""));
        assertNull(read(",\"tickers\":[\"OTHER\"]"));
        assertNull(read(",\"listings\":[{\"symbol\":\"TEST\",\"exchange\":\"TSXV\"},{\"symbol\":\"OTHER\",\"exchange\":\"NYSE\"}]"), "another company");
        assertNotNull(read(",\"listings\":[{\"symbol\":\"TEST\",\"exchange\":\"TSXV\"},{\"symbol\":\"TEST\",\"exchange\":\"NASDAQ\"}]"));
        assertNull(MarketNews.headline(Json.MAPPER.readTree("{\"title\":\"No time\"}")));
    }
}
