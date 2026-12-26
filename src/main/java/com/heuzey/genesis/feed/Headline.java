package com.heuzey.genesis.feed;

import java.net.URI;
import java.time.Instant;
import java.util.List;

/**
 * One news item.
 *
 * @param id      a later one with the same id replaces it
 * @param story   the text below the headline, or empty if the source sends none
 * @param symbols every stock it is about, as far as the source says
 * @param link    the article on the web, or null
 */
public record Headline(String id, Instant time, String title, String source, String story, List<String> symbols, URI link) {

    /** Whether there is more to see than the headline. */
    public boolean hasMore() {
        return !story.isEmpty() || link != null;
    }
}
