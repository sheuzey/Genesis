package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed.Side;

/** What the user asked for, before the rules turn it into an order. */
public sealed interface Intent {

    /**
     * A click on the ladder.
     *
     * @param marketable true if Control was held: always a limit at this price, even through the market
     */
    record Click(Side side, long price, long shares, Hours hours, boolean marketable) implements Intent {
    }

    /**
     * A limit at the current bid or ask, from one of the order buttons.
     *
     * @param price the bid or ask at the moment of the click, 0 if there was none
     */
    record AtQuote(Side side, Quote quote, long price, long shares, Hours hours) implements Intent {
    }

    enum Quote {
        BID, ASK
    }

    record Market(Side side, long shares) implements Intent {
    }

    /** Dragging a working order to a new price. A limit may be dragged through the market. */
    record Move(String orderId, long price) implements Intent {
    }
}
