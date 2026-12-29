package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;
import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Px;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/**
 * Size at each ladder row, summed across books.
 * VERIFY: if one venue appears in both books, this counts it twice.
 */
public final class Depth {

    private final Map<Long, Long> bids = new HashMap<>();
    private final Map<Long, Long> asks = new HashMap<>();

    public void rebuild(Collection<Book> books, LadderGrid grid) {
        rebuild(books, grid, null);
    }

    /**
     * The books can be a second old. A newer quote shows which of their prices are gone: every bid above the best bid, and
     * every ask below the best ask. It also has shares at a new best price that the books do not know yet.
     *
     * @param live a quote that is newer than the books, or null
     */
    public void rebuild(Collection<Book> books, LadderGrid grid, FeedEvent.Quote live) {
        bids.clear();
        asks.clear();
        long bid = live == null || live.bid() == null ? Long.MAX_VALUE : Px.of(live.bid());
        long ask = live == null || live.ask() == null ? 0 : Px.of(live.ask());
        long atBid = 0;
        long atAsk = 0;
        for (Book book : books) {
            for (Level level : book.bids()) {
                if (level.price() <= bid) {
                    bids.merge(grid.bidRow(level.price()), level.size(), Long::sum);
                    atBid += level.price() == bid ? level.size() : 0;
                }
            }
            for (Level level : book.asks()) {
                if (level.price() >= ask) {
                    asks.merge(grid.askRow(level.price()), level.size(), Long::sum);
                    atAsk += level.price() == ask ? level.size() : 0;
                }
            }
        }
        // The quote only has the shares of one exchange, and the books those of all.
        if (bid != Long.MAX_VALUE && live.bidSize() > atBid) {
            bids.merge(grid.bidRow(bid), live.bidSize() - atBid, Long::sum);
        }
        if (ask != 0 && live.askSize() > atAsk) {
            asks.merge(grid.askRow(ask), live.askSize() - atAsk, Long::sum);
        }
    }

    public long bid(long row) {
        return bids.getOrDefault(row, 0L);
    }

    public long ask(long row) {
        return asks.getOrDefault(row, 0L);
    }
}
