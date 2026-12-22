package com.heuzey.genesis.feed;

import java.math.BigDecimal;
import java.util.List;

/** A fixed, made-up position and set of orders around $100, to show what the ladder draws. */
public final class SimulatedAccount implements AccountFeed {

    @Override
    public void follow(String symbol, Listener listener) {
        listener.onSnapshot(new Snapshot(symbol,
                new Position(BigDecimal.valueOf(200), new BigDecimal("99.90"), new BigDecimal("34.50")),
                List.of(order("1", Side.SELL, "SELL", "LMT", "100.12", 100, false, false),
                        order("2", Side.SELL, "SELL", "STP", "99.80", 100, false, false),
                        order("3", Side.BUY, "BUY", "LMT", "99.90", 100, true, false),
                        order("4", Side.BUY, "BUY", "LMT", "99.90", 200, false, false),
                        order("5", Side.BUY, "BUY", "STP", "100.08", 100, false, true),
                        order("6", Side.SELL, "SELL", "LMT", "105.00", 50, false, false))));
    }

    private static Order order(String id, Side side, String instruction, String type, String price, int size,
                               boolean extended, boolean waiting) {
        return new Order(id, side, instruction, type, Px.of(new BigDecimal(price)), BigDecimal.valueOf(size), extended, waiting);
    }

    @Override
    public void close() {
    }
}
