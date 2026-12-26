package com.heuzey.genesis.measure;

import com.heuzey.genesis.alpaca.AlpacaNews;
import com.heuzey.genesis.alpaca.AlpacaStream;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.marketnews.MarketNews;
import com.heuzey.genesis.marketnews.MarketNewsStream;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.SocketStream;
import com.heuzey.genesis.schwab.SchwabNews;
import com.heuzey.genesis.schwab.SchwabStream;
import com.heuzey.genesis.sec.SecNews;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** What each source of news has, and how fast it is. */
final class NewsCheck {

    private final Access to;

    NewsCheck(Access to) {
        this.to = to;
    }

    /** What the sources have about one symbol. Schwab's docs do not mention its news feed, so this shows whether it works and what is in it. */
    void list(String symbol, Duration wait) throws Exception {
        try (AlpacaNews alpaca = new AlpacaNews(to.archive()); MarketNews market = new MarketNews(to.http(), to.releaseStream(), to.releases());
             SecNews sec = new SecNews(to.filings())) {
            show("Alpaca's newest page for " + symbol, "No news from Alpaca", () -> alpaca.newest(symbol).headlines());
            show("MarketNewsAPI's newest page for " + symbol, "No news from MarketNewsAPI", () -> market.newest(symbol));
            show("The SEC's newest filings for " + symbol, "No filings from the SEC", () -> sec.newest(symbol));
        }
        // Genesis asks for a second symbol with another command, so that is tried as well.
        List<String> symbols = List.of(symbol, symbol.equals("AAPL") ? "MSFT" : "AAPL");
        Path capture = to.capture("NEWS-", symbol, Instant.now());
        Map<String, List<JsonNode>> received = fromSchwab(symbols, wait);
        List<String> raw = new ArrayList<>();
        for (String s : symbols) {
            List<JsonNode> all = received.getOrDefault(s, List.of());
            all.forEach(c -> raw.add(c.toString()));
            System.out.println("\n" + NewsReport.ofMessages("Schwab's feed for " + s, all));
        }
        Files.write(capture, raw);
        System.out.println("Raw messages: " + capture);
    }

    private static void show(String name, String without, Callable<List<Headline>> source) throws Exception {
        try {
            System.out.println(NewsReport.of(name, source.call()));
        } catch (IOException e) {
            System.out.println(without + ": " + e.getMessage() + "\n");
        }
    }

    /** The messages by symbol. */
    private Map<String, List<JsonNode>> fromSchwab(List<String> symbols, Duration wait) throws Exception {
        Map<String, List<JsonNode>> received = new ConcurrentHashMap<>();
        try (SchwabStream stream = to.schwabStream(new SchwabStream.Listener() {
            @Override
            public void onData(String service, JsonNode content, Arrival at) {
                received.computeIfAbsent(content.path("key").asString("?"), k -> new CopyOnWriteArrayList<>()).add(content);
            }

            @Override
            public void onLost(String reason) {
                System.out.println("Connection lost: " + reason);
            }
        })) {
            for (String s : symbols) {
                try {
                    stream.subscribe(SchwabNews.SERVICE, s, SchwabNews.FIELDS);
                    System.out.println("Schwab accepted the request for " + s + ". Listening for " + wait.toSeconds() + " seconds.");
                    Thread.sleep(wait);
                } catch (IOException e) {
                    System.out.println("No news for " + s + ": " + e.getMessage());
                }
            }
        }
        return received;
    }

    /** All press releases from MarketNewsAPI beside all of Alpaca's articles, as they arrive. */
    String speed(Duration length) throws Exception {
        System.out.println(ClockCheck.offset());
        NewsSpeed speed = new NewsSpeed(Instant.now());
        List<SocketStream> open = new ArrayList<>();
        try {
            try {
                listenToReleases(speed, open);
            } catch (IOException e) {
                System.out.println("Not listening to MarketNewsAPI: " + e.getMessage());
            }
            try {
                listenToAlpaca(speed, open);
            } catch (IOException e) {
                System.out.println("Not listening to Alpaca's news: " + e.getMessage());
            }
            if (open.isEmpty()) {
                return "";
            }
            System.out.println("Listening for " + (length.toMinutes() > 0 ? length.toMinutes() + " minutes" : length.toSeconds() + " seconds") + ".");
            Thread.sleep(length);
        } finally {
            open.forEach(SocketStream::close);
        }
        String report = speed.report();
        System.out.println("\n" + report);
        return report;
    }

    private void listenToReleases(NewsSpeed speed, List<SocketStream> open) throws Exception {
        MarketNewsStream market = MarketNewsStream.connect(to.http(), to.releaseStream(), to.releases(), new MarketNewsStream.Listener() {
            @Override
            public void onArticle(JsonNode article, Arrival at) {
                show(speed, "MarketNewsAPI", MarketNews.headline(article), at);
            }

            @Override
            public void onDailyLimit() {
                System.out.println("MarketNewsAPI's messages for today are used up.");
            }

            @Override
            public void onLost(String reason) {
                System.out.println("MarketNewsAPI connection lost: " + reason);
            }
        });
        open.add(market);
        speed.expect("MarketNewsAPI");
        market.subscribe(MarketNewsStream.RELEASES);
    }

    private void listenToAlpaca(NewsSpeed speed, List<SocketStream> open) throws Exception {
        AlpacaStream articles = AlpacaStream.news(to.http(), to.alpaca(), to.secrets(), new AlpacaStream.Listener() {
            @Override
            public void onData(String type, JsonNode message, Arrival at) {
                if (type.equals("n")) {
                    show(speed, "Alpaca", AlpacaNews.headline(message), at);
                }
            }

            @Override
            public void onLost(String reason) {
                System.out.println("Alpaca connection lost: " + reason);
            }
        });
        open.add(articles);
        speed.expect("Alpaca");
        articles.subscribe("*");
    }

    private static void show(NewsSpeed speed, String source, Headline h, Arrival at) {
        String line = h == null ? null : speed.add(source, h, at.wall());
        if (line != null) {
            System.out.println(line);
        }
    }
}
