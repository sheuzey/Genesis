package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.orders.Intent;

/** The buttons that trade at the current quote, in screen order. A null quote means a market order. */
enum QuickOrder {
    JOIN_BID("Join Bid", Side.BUY, Intent.Quote.BID),
    BUY_ASK("Buy Ask", Side.BUY, Intent.Quote.ASK),
    BUY_MARKET("Buy MKT", Side.BUY, null),
    SELL_MARKET("Sell MKT", Side.SELL, null),
    SELL_BID("Sell Bid", Side.SELL, Intent.Quote.BID),
    JOIN_ASK("Join Ask", Side.SELL, Intent.Quote.ASK);

    private final String text;
    final Side side;
    final Intent.Quote quote;

    QuickOrder(String text, Side side, Intent.Quote quote) {
        this.text = text;
        this.side = side;
        this.quote = quote;
    }

    /** Where the order would trade or rest: a market order takes the other side's quote. */
    boolean atBid() {
        return quote == null ? side == Side.SELL : quote == Intent.Quote.BID;
    }

    /** What the button says, such as "Buy Ask +5¢". */
    String text(long offsetCents) {
        return quote == null || offsetCents == 0 ? text : text + (side == Side.BUY ? " +" : " -") + offsetCents + "¢";
    }

    String help(long offsetCents) {
        String start = side == Side.BUY ? "Buy " : "Sell ";
        if (quote == null) {
            return start + "at market, REG only";
        }
        String where = offsetCents == 0 ? "at" : offsetCents + "¢ " + (side == Side.BUY ? "above" : "below");
        return start + "limit " + where + (quote == Intent.Quote.BID ? " the bid" : " the ask");
    }
}
