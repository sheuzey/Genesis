package com.heuzey.genesis.chart;

import com.heuzey.genesis.feed.Headline.Kind;

import java.util.Set;

/** The news. @param kinds which ones to list */
public record NewsSetup(Set<Kind> kinds) implements PaneSetup {

    public static final NewsSetup DEFAULT = new NewsSetup(Set.of(Kind.ARTICLE, Kind.RELEASE, Kind.FILING));
}
