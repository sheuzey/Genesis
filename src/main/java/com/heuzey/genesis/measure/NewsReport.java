package com.heuzey.genesis.measure;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.schwab.SchwabNews;
import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Sums up what a source of news has about one symbol. */
final class NewsReport {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("EEE d MMM yyyy HH:mm", Locale.US).withZone(FeedInfo.MARKET);
    private static final int SHOWN = 8;

    private NewsReport() {
    }

    static String of(String name, Collection<Headline> headlines) {
        if (headlines.isEmpty()) {
            return name + ": no headlines";
        }
        List<Headline> newestFirst = headlines.stream().collect(Collectors.toMap(Headline::id, h -> h, (a, b) -> b)).values().stream()
                .sorted(Comparator.comparing(Headline::time).reversed()).toList();
        StringBuilder text = new StringBuilder(name + ": " + newestFirst.size() + " different headlines, from "
                + TIME.format(newestFirst.getLast().time()) + " to " + TIME.format(newestFirst.getFirst().time()) + " ET\n");
        text.append("  With a story: ").append(newestFirst.stream().filter(h -> !h.story().isEmpty()).count())
                .append(", with a link: ").append(newestFirst.stream().filter(h -> h.link() != null).count())
                .append("\n  Sources: ").append(count(newestFirst, Headline::source)).append('\n');
        newestFirst.stream().limit(SHOWN).forEach(h -> text.append("  ").append(TIME.format(h.time())).append("  ").append(h.title())
                .append(" (").append(h.source()).append(")\n"));
        return text.toString();
    }

    /** The same for Schwab's messages, with what is not known about them yet. */
    static String ofMessages(String name, List<JsonNode> messages) {
        return of(name, messages.stream().map(c -> SchwabNews.headline(c, Instant.now())).filter(Objects::nonNull).toList()).stripTrailing()
                + "\n  Messages: " + messages.size()
                + ", with web page markup: " + messages.stream().filter(c -> c.path("10").asString("").matches("(?s).*</?[a-zA-Z].*")).count()
                + "\n  Status: " + count(messages, c -> c.path("3").asString("none"))
                + "\n  Languages: " + count(messages, c -> c.path("11").asString("none")) + "\n";
    }

    private static <T> Map<String, Long> count(List<T> all, Function<T, String> what) {
        return all.stream().collect(Collectors.groupingBy(what, TreeMap::new, Collectors.counting()));
    }
}
