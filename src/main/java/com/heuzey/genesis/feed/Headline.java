package com.heuzey.genesis.feed;

import java.time.Instant;
import java.util.List;

/**
 * One news item.
 *
 * @param id      a later one with the same id replaces it
 * @param story   the text below the headline, or empty if the source sends none
 * @param symbols every stock it is about, as far as the source says
 */
public record Headline(String id, Instant time, String title, String source, String story, List<String> symbols) {
}
