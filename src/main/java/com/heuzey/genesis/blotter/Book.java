package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.AccountFeed;
import com.heuzey.genesis.orders.OrderDesk;

import java.util.function.Supplier;

/**
 * An account that the blotter can show.
 *
 * @param real false for pretend money
 * @param desk gives what cancels its orders, or null if nothing may be. Asked for only once something is cancelled
 */
public record Book(String name, boolean real, AccountFeed account, Supplier<OrderDesk> desk) {
}
