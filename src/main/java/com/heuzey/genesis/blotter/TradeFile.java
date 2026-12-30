package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.BookedTrades.Trade;
import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.MarketHours;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Trades as a CSV file that Chronicles imports. It is laid out like an account statement from thinkorswim, with only the
 * parts and columns that Chronicles reads: each fill, and in a part of their own the fees of each. Chronicles joins the two
 * by time, stock, side, shares and price, and by the same knows a fill that it already has. All times are New York time.
 */
public final class TradeFile {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("MM/dd/yy HH:mm:ss").withZone(FeedInfo.MARKET);
    private static final DateTimeFormatter DATE_AND_TIME = DateTimeFormatter.ofPattern("MM/dd/yy,HH:mm:ss").withZone(FeedInfo.MARKET);
    /** Chronicles leaves out a price or fee with more. */
    private static final int DECIMALS = 6;

    private TradeFile() {
    }

    /** @param trades oldest first */
    public static String of(List<Trade> trades) {
        StringBuilder fees = new StringBuilder("Cash Balance\nDATE,TIME,TYPE,DESCRIPTION,Misc Fees,Commissions & Fees\n");
        StringBuilder fills = new StringBuilder("Account Trade History\nExec Time,Side,Qty,Pos Effect,Symbol,Type,Price\n");
        for (Trade t : trades) {
            boolean bought = t.shares().signum() > 0;
            String shares = (bought ? "+" : "") + plain(t.shares());
            // Schwab's own programs write BRK/B, and others BRK.B.
            String symbol = t.symbol().replace('.', '/');
            String price = plain(t.price());
            fees.append(DATE_AND_TIME.format(t.at())).append(",TRD,").append(bought ? "BOT " : "SOLD ").append(shares).append(' ').append(symbol)
                    .append(" @").append(price).append(',').append(plain(t.fees())).append(',').append(plain(t.commission())).append('\n');
            fills.append(TIME.format(t.at())).append(bought ? ",BUY," : ",SELL,").append(shares)
                    .append(t.opens() == null ? ",," : t.opens() ? ",TO OPEN," : ",TO CLOSE,").append(symbol)
                    .append(t.fund() ? ",ETF," : ",STOCK,").append(price).append('\n');
        }
        return fees.append('\n').append(fills).toString();
    }

    private static String plain(BigDecimal n) {
        BigDecimal kept = n.scale() > DECIMALS ? n.setScale(DECIMALS, RoundingMode.HALF_EVEN) : n;
        return kept.signum() == 0 ? "0" : kept.stripTrailingZeros().toPlainString();
    }

    /** The day on which the last so many trading days begin. Today counts as one, unless the market is closed all day. */
    public static LocalDate first(LocalDate today, int tradingDays) {
        LocalDate day = today;
        for (int left = tradingDays; ; day = day.minusDays(1)) {
            if (!MarketHours.isClosed(day) && --left <= 0) {
                return day;
            }
        }
    }

    /** Such as "Genesis trades 2026-01-05 to 2026-01-09.csv". */
    public static String name(LocalDate first, LocalDate last) {
        return "Genesis trades " + first + (first.equals(last) ? "" : " to " + last) + ".csv";
    }
}
