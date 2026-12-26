package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountFeed;

/**
 * An account that the blotter can show.
 *
 * @param real false for pretend money
 */
public record Book(String name, boolean real, AccountFeed account) {
}
