package com.heuzey.genesis.measure;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.schwab.SchwabNews;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Sums up what Schwab's news feed sent for one symbol. */
final class NewsReport {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEE d MMM HH:mm", Locale.US).withZone(FeedInfo.MARKET);
    private static final int SHOWN = 8;

    private NewsReport() {
    }

    static String of(String symbol, List<JsonNode> messages) {
        List<Headline> headlines = messages.stream().map(c -> SchwabNews.headline(c, Instant.now())).filter(Objects::nonNull).toList();
        if (headlines.isEmpty()) {
            return symbol + ": " + messages.size() + " messages, no headlines";
        }
        List<Headline> newestFirst = headlines.stream().collect(Collectors.toMap(Headline::id, h -> h, (a, b) -> b)).values().stream()
                .sorted(Comparator.comparing(Headline::time).reversed()).toList();
        StringBuilder text = new StringBuilder(symbol + ": " + messages.size() + " messages, " + newestFirst.size() + " different headlines, from "
                + TIME.format(newestFirst.getLast().time()) + " to " + TIME.format(newestFirst.getFirst().time()) + " ET\n");
        text.append("  With a story: ").append(newestFirst.stream().filter(h -> !h.story().isEmpty()).count())
                .append(", with web page markup: ").append(messages.stream().filter(c -> c.path("10").asString("").matches("(?s).*</?[a-zA-Z].*")).count())
                .append("\n  Sources: ").append(count(messages, c -> c.path("9").asString("none")))
                .append("\n  Status: ").append(count(messages, c -> c.path("3").asString("none")))
                .append("\n  Languages: ").append(count(messages, c -> c.path("11").asString("none"))).append('\n');
        newestFirst.stream().limit(SHOWN).forEach(h -> text.append("  ").append(TIME.format(h.time())).append("  ").append(h.title())
                .append(" (").append(h.source()).append(")\n"));
        return text.toString();
    }

    private static Map<String, Long> count(List<JsonNode> messages, Function<JsonNode, String> what) {
        return messages.stream().collect(Collectors.groupingBy(what, TreeMap::new, Collectors.counting()));
    }
}
