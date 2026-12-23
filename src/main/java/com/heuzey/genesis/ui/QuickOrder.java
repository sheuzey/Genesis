package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.orders.Intent;

/** The buttons that trade at the current quote, in screen order. A null quote means a market order. */
enum QuickOrder {
    JOIN_BID("Join Bid", Side.BUY, Intent.Quote.BID, "Buy limit at the bid"),
    BUY_ASK("Buy Ask", Side.BUY, Intent.Quote.ASK, "Buy limit at the ask"),
    BUY_MARKET("Buy MKT", Side.BUY, null, "Buy at market, REG only"),
    SELL_MARKET("Sell MKT", Side.SELL, null, "Sell at market, REG only"),
    SELL_BID("Sell Bid", Side.SELL, Intent.Quote.BID, "Sell limit at the bid"),
    JOIN_ASK("Join Ask", Side.SELL, Intent.Quote.ASK, "Sell limit at the ask");

    final String text;
    final Side side;
    final Intent.Quote quote;
    final String help;

    QuickOrder(String text, Side side, Intent.Quote quote, String help) {
        this.text = text;
        this.side = side;
        this.quote = quote;
        this.help = help;
    }

    /** Where the order would trade or rest: a market order takes the other side's quote. */
    boolean atBid() {
        return quote == null ? side == Side.SELL : quote == Intent.Quote.BID;
    }
}
