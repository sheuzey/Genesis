package com.heuzey.genesis.ladder;

import com.heuzey.genesis.feed.DepthListener.Book;
import com.heuzey.genesis.feed.DepthListener.Level;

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
        bids.clear();
        asks.clear();
        for (Book book : books) {
            for (Level level : book.bids()) {
                bids.merge(grid.bidRow(level.price()), level.size(), Long::sum);
            }
            for (Level level : book.asks()) {
                asks.merge(grid.askRow(level.price()), level.size(), Long::sum);
            }
        }
    }

    public long bid(long row) {
        return bids.getOrDefault(row, 0L);
    }

    public long ask(long row) {
        return asks.getOrDefault(row, 0L);
    }
}
