package com.heuzey.genesis.feed;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * One news item.
 *
 * @param id      a later one with the same id replaces it
 * @param story   the text below the headline, or empty if the source sends none
 * @param symbols every stock it is about, as far as the source says
 * @param link    the article on the web, or null
 */
public record Headline(String id, Instant time, String title, String source, String story, List<String> symbols, URI link, Kind kind) {

    public enum Kind {
        ARTICLE,
        /** What a company told everyone, over a wire service. */
        RELEASE,
        /** What a company told the SEC. */
        FILING,
        /** The same, but routine, such as the trades of insiders. */
        MINOR;

        public static final Set<Kind> ALL = Set.of(values());
    }

    public Headline(String id, Instant time, String title, String source, String story, List<String> symbols, URI link) {
        this(id, time, title, source, story, symbols, link, Kind.ARTICLE);
    }

    /** Null for anything but a web page. */
    public static URI link(String address) {
        try {
            return address.matches("https?://.+") ? URI.create(address) : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    Headline withStory(String newStory) {
        return new Headline(id, time, title, source, newStory, symbols, link, kind);
    }

    /** The headline without what two sources can write differently. */
    public String words() {
        return title.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** Whether there is more to see than the headline. */
    public boolean hasMore() {
        return !story.isEmpty() || link != null;
    }
}
