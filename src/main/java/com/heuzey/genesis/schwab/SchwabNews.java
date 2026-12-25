package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.KeptConnection;
import com.heuzey.genesis.feed.NewsFeed;
import com.heuzey.genesis.net.Arrival;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * News over the stream that {@link SchwabDepthFeed} owns. VERIFY: Schwab's own docs do not have this service. The schwab-py
 * project worked it out, so it can change or stop. The ladder must never suffer from that: news is asked for last,
 * only while a window shows it, and a missing answer does not count against the connection.
 */
public final class SchwabNews implements NewsFeed {

    public static final String SERVICE = "NEWS_HEADLINE";
    public static final String FIELDS = "0,1,2,3,4,5,6,7,8,9,10,11";

    /** Before the symbols whose news the connection follows. Small letters come after every symbol, so the ladder goes first. */
    private static final String MARK = "news ";
    /** The ladder's own requests have to wait this long at most. */
    private static final Duration PATIENCE = Duration.ofSeconds(4);

    /** Everyone who follows the news of one symbol, and what came so far. */
    private static final class Route {
        private final List<Listener> listeners = new ArrayList<>();
        private final Map<String, Headline> headlines = new LinkedHashMap<>();
        private FeedEvent.State state;

        /** Schwab sends the recent ones only once, so a later listener gets them from here. */
        synchronized void add(Listener listener) {
            listeners.add(listener);
            if (state != null) {
                listener.onState(state);
            }
            headlines.values().forEach(listener::onHeadline);
        }

        /** Returns true if nobody is left. */
        synchronized boolean remove(Listener listener) {
            listeners.remove(listener);
            return listeners.isEmpty();
        }

        synchronized void onState(FeedEvent.State newState) {
            state = newState;
            listeners.forEach(l -> l.onState(newState));
        }

        synchronized void onHeadline(Headline h) {
            if (!h.equals(headlines.put(h.id(), h))) {
                listeners.forEach(l -> l.onHeadline(h));
            }
        }
    }

    private final KeptConnection<SchwabStream> connection;
    private final Map<String, Route> routes = new ConcurrentHashMap<>();

    SchwabNews(KeptConnection<SchwabStream> connection) {
        this.connection = connection;
    }

    @Override
    public synchronized void subscribe(String symbol, Listener listener) {
        Route route = routes.computeIfAbsent(symbol, s -> new Route());
        route.add(listener);
        connection.follow(MARK + symbol, route::onState);
    }

    @Override
    public synchronized void unsubscribe(Listener listener) {
        routes.forEach((symbol, route) -> {
            if (route.remove(listener)) {
                routes.remove(symbol);
                connection.unfollow(MARK + symbol);
            }
        });
    }

    void deliver(JsonNode content, Arrival at) {
        Route route = routes.get(content.path("key").asString(""));
        Headline h = route == null ? null : headline(content, at.wall());
        if (h != null) {
            route.onHeadline(h);
        }
    }

    // For the one who owns the connection

    /** Whether the connection follows this for its news. */
    static boolean owns(String followed) {
        return followed.startsWith(MARK);
    }

    static void subscribe(SchwabStream stream, String followed) throws Exception {
        stream.subscribe(SERVICE, followed.substring(MARK.length()), FIELDS, PATIENCE);
    }

    static void unsubscribe(SchwabStream stream, String followed) throws Exception {
        try {
            stream.unsubscribe(SERVICE, followed.substring(MARK.length()), PATIENCE);
        } catch (SchwabStream.Refused e) {
            // Then its news goes on arriving, and nobody listens.
        }
    }

    // Reading the messages

    /** Null without a headline. */
    public static Headline headline(JsonNode c, Instant arrived) {
        String title = plain(c.path("4").asString("")).replace('\n', ' ');
        if (title.isEmpty()) {
            return null;
        }
        long millis = c.path("1").asLong(0);
        String id = Stream.of("2", "5").map(f -> c.path(f).asString("")).filter(s -> !s.isEmpty()).findFirst().orElse(millis + title);
        return new Headline(id, millis > 0 ? Instant.ofEpochMilli(millis) : arrived, title, c.path("9").asString("").strip(),
                plain(c.path("10").asString("")), symbols(c.path("7")));
    }

    /** A list, or one text with commas. */
    private static List<String> symbols(JsonNode n) {
        List<String> all = new ArrayList<>();
        n.forEach(s -> all.add(s.asString("")));
        return (all.isEmpty() ? Stream.of(n.asString("").split(",")) : all.stream()).map(String::strip).filter(s -> !s.isEmpty()).toList();
    }

    /** Takes web page markup out of a text, if there is any. */
    static String plain(String text) {
        return text.replaceAll("(?is)<(script|style)\\b.*?</\\1>", "").replaceAll("(?i)</?(p|div|br|tr|li|ul|ol|table|h[1-6])\\b[^>]*>", "\n")
                .replaceAll("</?[a-zA-Z][^>]*>", "")
                .replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
                .replace("&apos;", "'").replace("&amp;", "&")
                .replaceAll("[ \\t\\x0B\\f\\r\\u00a0]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n").strip();
    }
}
