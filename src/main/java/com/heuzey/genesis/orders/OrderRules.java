package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed.Order;
import com.heuzey.genesis.feed.AccountFeed.Position;
import com.heuzey.genesis.feed.AccountFeed.Side;
import com.heuzey.genesis.feed.DepthListener.Borrow;
import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.DepthListener.Top;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.OrderRequest.Type;

import java.math.BigDecimal;
import java.util.List;

/** Decides which order an action means, and whether it may be sent. No state and no UI. */
public final class OrderRules {

    /**
     * Everything the rules look at.
     *
     * @param halted   why no new order may be sent at all, or null
     * @param position null while unknown
     * @param working  open orders for this symbol, including ones just sent
     */
    public record Context(String symbol, String halted, Session session, Position position, List<Order> working, Top top,
                          Shorting shorting) {
    }

    /** How far through the market Flatten and Reverse price their limit outside regular hours, in hundredths of a percent. */
    private static final int THROUGH_BPS = 50;

    public Decision decide(Intent intent, Context c) {
        if (c.halted != null) {
            return Decision.blocked(intent, c.halted);
        }
        if (c.top == null || c.top.last() <= 0) {
            return Decision.blocked(intent, "Waiting for a price");
        }
        if (c.position == null) {
            return Decision.blocked(intent, "The position is not known");
        }
        return switch (intent) {
            case Intent.Click i -> click(i, c);
            case Intent.AtQuote i -> atQuote(i, c);
            case Intent.Market i -> market(i, c);
            case Intent.Move i -> move(i, c);
        };
    }

    private Decision click(Intent.Click i, Context c) {
        boolean stop = !i.marketable() && beyond(i.side(), i.price(), c.top.last());
        OrderRequest r = new OrderRequest(c.symbol, Instruction.of(i.side(), c.position.shares()), stop ? Type.STOP : Type.LIMIT,
                i.price(), i.shares(), stop ? Hours.REG : i.hours());
        return check(i, r, i.marketable(), null, c);
    }

    /** Always a limit, even if the last trade was outside the quote and a plain click there would be a stop. */
    private Decision atQuote(Intent.AtQuote i, Context c) {
        if (i.price() <= 0) {
            return Decision.blocked(i, i.quote() == Intent.Quote.BID ? "There is no bid right now" : "There is no ask right now");
        }
        long price = offset(i);
        if (price <= 0) {
            return Decision.blocked(i, "The offset is more than the price");
        }
        return check(i, new OrderRequest(c.symbol, Instruction.of(i.side(), c.position.shares()), Type.LIMIT, price, i.shares(),
                i.hours()), true, null, c);
    }

    /** The limit with the offset. If that is between two valid prices, the one closer to the quote, so it never costs more than asked for. */
    private static long offset(Intent.AtQuote i) {
        if (i.offset() == 0) {
            return i.price();
        }
        boolean buy = i.side() == Side.BUY;
        long price = i.price() + (buy ? i.offset() : -i.offset());
        long over = Math.floorMod(price, Px.tick(price));
        return over == 0 ? price : buy ? price - over : price - over + Px.tick(price);
    }

    private Decision market(Intent.Market i, Context c) {
        return check(i, new OrderRequest(c.symbol, Instruction.of(i.side(), c.position.shares()), Type.MARKET, 0, i.shares(),
                i.hours()), false, null, c);
    }

    /** A moved order keeps its type, so a limit dragged through the market becomes marketable. */
    private Decision move(Intent.Move i, Context c) {
        Order o = c.working.stream().filter(w -> w.id().equals(i.orderId())).findFirst().orElse(null);
        if (o == null) {
            return Decision.blocked(i, "That order is no longer working");
        }
        Type type = o.type().equals("LMT") ? Type.LIMIT : o.type().equals("STP") ? Type.STOP : null;
        Instruction instruction = Instruction.parse(o.instruction());
        if (type == null || instruction == null || o.waiting() || o.remaining().stripTrailingZeros().scale() > 0) {
            return Decision.blocked(i, "Move this order in thinkorswim");
        }
        OrderRequest r = new OrderRequest(c.symbol, instruction, type, i.price(), o.remaining().longValue(),
                o.extended() ? Hours.EXT : Hours.REG);
        if (type == Type.STOP && !beyond(o.side(), i.price(), c.top.last())) {
            return refuse(i, r, "A stop cannot be moved to this side of the market");
        }
        if (instruction != Instruction.of(o.side(), c.position.shares())) {
            return refuse(i, r, "This order no longer fits the position. Cancel it instead");
        }
        // While its hours are closed it just waits at the new price, so it is not marketable yet.
        return check(i, r, c.session.fills(r.hours()), o, c);
    }

    /** Above the market for a buy, below it for a sell: where a plain click means a stop. */
    private static boolean beyond(Side side, long price, long last) {
        return side == Side.BUY ? price > last : price < last;
    }

    private static Decision refuse(Intent i, OrderRequest r, String why) {
        return new Decision(i, r, why, false, false, false);
    }

    /** @param replaced the order this one takes the place of, or null */
    private Decision check(Intent i, OrderRequest r, boolean marketable, Order replaced, Context c) {
        boolean buy = r.instruction().side() == Side.BUY;
        boolean crosses = marketable && r.type() == Type.LIMIT
                && (buy ? c.top.ask() > 0 && r.price() >= c.top.ask() : c.top.bid() > 0 && r.price() <= c.top.bid());
        boolean waits = r.hours() == Hours.REG && c.session != Session.REGULAR;
        String why = session(r, crosses, c.session);
        if (why == null) {
            why = values(r);
        }
        if (why == null) {
            why = position(r, replaced, c);
        }
        if (why == null && r.instruction() == Instruction.SELL_SHORT) {
            why = shortSale(r, c);
        }
        boolean confirm = r.instruction() == Instruction.SELL_SHORT && c.shorting != null && c.shorting.borrow() == Borrow.HARD;
        return new Decision(i, r, why, confirm, crosses, waits);
    }

    private static String session(OrderRequest r, boolean crosses, Session s) {
        if (s == Session.UNKNOWN) {
            return "Today's market hours are not known yet";
        }
        if (s != Session.REGULAR && r.type() == Type.STOP) {
            return "Stops only work in regular hours";
        }
        if (s != Session.REGULAR && r.type() == Type.MARKET) {
            return "Market orders only work in regular hours";
        }
        if (r.type() == Type.MARKET && r.hours() != Hours.REG) {
            return "Choose REG for market orders";
        }
        if (s == Session.CLOSED && r.hours() == Hours.EXT) {
            return "Extended hours are closed";
        }
        if (crosses && !s.fills(r.hours())) {
            return s == Session.GAP ? "Nothing can fill during the session gap" : "Choose EXT to fill now, outside regular hours";
        }
        return null;
    }

    private static String values(OrderRequest r) {
        if (r.shares() <= 0) {
            return "Enter a quantity";
        }
        if (r.type() != Type.MARKET && (r.price() <= 0 || r.price() % Px.tick(r.price()) != 0)) {
            return "Not a valid price";
        }
        return null;
    }

    private static String position(OrderRequest r, Order replaced, Context c) {
        List<Order> others = c.working.stream().filter(o -> replaced == null || !o.id().equals(replaced.id())).toList();
        BigDecimal held = c.position.shares().abs();
        BigDecimal sameSide = others.stream().filter(o -> o.side() == r.instruction().side()).map(Order::remaining)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (!r.instruction().opens()) {
            BigDecimal left = held.subtract(sameSide).max(BigDecimal.ZERO);
            return BigDecimal.valueOf(r.shares()).compareTo(left) <= 0 ? null : "Only " + OrderDesk.shares(left) + " more can be "
                    + (r.instruction() == Instruction.SELL ? "sold" : "covered") + ". Use Reverse to go the other way";
        }
        if (held.signum() == 0 && others.stream().anyMatch(o -> o.side() != r.instruction().side() && !o.waiting())) {
            return "While flat, orders can only work on one side";
        }
        return null;
    }

    private static String shortSale(OrderRequest r, Context c) {
        Borrow borrow = c.shorting == null ? Borrow.UNKNOWN : c.shorting.borrow();
        if (borrow == Borrow.NONE) {
            return "This stock cannot be shorted";
        }
        if (borrow == Borrow.UNKNOWN || c.shorting.restricted() == null) {
            return "Not known yet whether this stock can be shorted";
        }
        if (c.shorting.restricted() && (r.type() != Type.LIMIT || c.top.bid() <= 0 || r.price() <= c.top.bid())) {
            return "Short sale restriction: only limits above the bid";
        }
        return null;
    }

    /** The order that closes a position now, or null if it cannot be priced or nothing can fill. */
    OrderRequest closing(String symbol, BigDecimal position, Session s, Top top) {
        boolean sell = position.signum() > 0;
        Instruction instruction = sell ? Instruction.SELL : Instruction.BUY_TO_COVER;
        long shares = position.abs().longValue();
        if (s == Session.REGULAR) {
            return new OrderRequest(symbol, instruction, Type.MARKET, 0, shares, Hours.REG);
        }
        long price = through(sell ? Side.SELL : Side.BUY, top);
        return !s.fills(Hours.EXT) || price <= 0 ? null : new OrderRequest(symbol, instruction, Type.LIMIT, price, shares, Hours.EXT);
    }

    /** A price beyond the far side of the quote, or 0 without a quote. */
    long through(Side side, Top top) {
        long quote = top == null ? 0 : side == Side.SELL ? top.bid() : top.ask();
        if (quote <= 0) {
            return 0;
        }
        long tick = Px.tick(quote);
        long ticks = Math.max(1, quote * THROUGH_BPS / 10_000 / tick);
        long price = side == Side.SELL ? quote - ticks * tick : quote + ticks * tick;
        return price - Math.floorMod(price, Px.tick(Math.max(1, price)));
    }

    /** False when a change of position has left an order with the wrong instruction, or with too many shares to close. */
    public static boolean fits(Order o, Position p) {
        Instruction i = Instruction.parse(o.instruction());
        if (i == null || o.waiting()) {
            return true;
        }
        return i == Instruction.of(o.side(), p.shares()) && (i.opens() || o.remaining().compareTo(p.shares().abs()) <= 0);
    }
}
