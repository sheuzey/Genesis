package com.heuzey.genesis.ui;

import com.heuzey.genesis.feed.DepthListener.Shorting;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.orders.Decision;
import com.heuzey.genesis.orders.Intent;
import com.heuzey.genesis.orders.OrderManager;
import com.heuzey.genesis.orders.OrderRequest;

import java.util.function.BooleanSupplier;

/**
 * What happens between a click and an order: ask first or send at once, and send only what was shown.
 * It also knows which broker this ladder trades with, simulated or real. No drawing here.
 */
final class OrderTicket {

    /** Something waiting for Send. {@code decision} is null for Flatten and Reverse. */
    private record Question(String text, Decision decision, Runnable action) {
    }

    private static final long HINT_LASTS = 6_000_000_000L;

    private final BooleanSupplier autoSend;
    private final Runnable changed;
    private OrderManager orders;
    private boolean live;
    private Question question;
    /** Why the last click did nothing. Shown for a few seconds, or until there is newer news. */
    private String hint = "";
    private long hintUntil;
    private OrderManager.Notice seen;

    /** @param changed called when there is something new to show */
    OrderTicket(OrderManager orders, BooleanSupplier autoSend, Runnable changed) {
        this.orders = orders;
        this.autoSend = autoSend;
        this.changed = changed;
    }

    OrderManager orders() {
        return orders;
    }

    boolean live() {
        return live;
    }

    /** Switches between simulated and real orders. Nothing half done carries over. */
    void use(OrderManager next, boolean real) {
        orders = next;
        live = real;
        question = null;
        hint = "";
        changed.run();
    }

    /** Drops an unanswered question, because it was about another symbol. */
    void forgetQuestion() {
        question = null;
        changed.run();
    }

    void clearHint() {
        hint = "";
        changed.run();
    }

    void hint(String text) {
        hint = text;
        hintUntil = System.nanoTime() + HINT_LASTS;
        seen = orders.notice();
        changed.run();
    }

    /** The hint, or empty once it is old or something newer happened. */
    String hint() {
        if (System.nanoTime() > hintUntil || orders.notice() != seen) {
            hint = "";
        }
        return hint;
    }

    /** What is being asked, or null. */
    String question() {
        return question == null ? null : question.text;
    }

    /** The order that waits for Send, or null. */
    Decision waiting() {
        return question == null ? null : question.decision;
    }

    /**
     * Sends or asks about an order the user was shown. The market may have moved since, so it is checked again.
     *
     * @return false if it can no longer go out as shown
     */
    boolean place(Decision shown, Shorting shorting, long clickedAt) {
        Decision now = orders.decide(shown.intent());
        if (!stillFits(shown, now)) {
            return false;
        }
        if (autoSend.getAsBoolean() && !now.mustConfirm()) {
            question = null;
            hint = "";
            orders.submit(shown, clickedAt);
            changed.run();
            return true;
        }
        String price = shown.request().price() > 0 ? " at " + Px.format(shown.request().price()) : "";
        String rate = !now.mustConfirm() ? "" : "  Hard to borrow"
                + (shorting == null || shorting.rate() == null ? "" : ", " + shorting.rate().toPlainString() + "% a year");
        ask(new Question(prefix() + (shown.intent() instanceof Intent.Move ? "Move " : "Send ") + shown.label() + price + "?" + rate, shown, null));
        return true;
    }

    /** Only the order that was shown may go out. */
    private boolean stillFits(Decision shown, Decision now) {
        if (now.allowed() && shown.request().equals(now.request())) {
            return true;
        }
        hint("Not sent: " + (now.allowed() ? "the market moved" : now.blocked()));
        return false;
    }

    void flatten() {
        run(prefix() + "Cancel all orders and close the position?", orders::flatten, false);
    }

    void reverse() {
        Decision d = orders.reverseWouldOpen();
        if (d.allowed()) {
            run(prefix() + "Close the position, then " + d.label() + "?" + (d.mustConfirm() ? "  Hard to borrow" : ""),
                    orders::reverse, d.mustConfirm());
        } else {
            hint("Cannot reverse: " + d.blocked());
        }
    }

    /** Asks first unless Auto Send is on. */
    private void run(String text, Runnable action, boolean mustAsk) {
        if (autoSend.getAsBoolean() && !mustAsk) {
            hint = "";
            action.run();
            changed.run();
        } else {
            ask(new Question(text, null, action));
        }
    }

    private void ask(Question q) {
        hint = "";
        question = q;
        changed.run();
    }

    void answer(boolean yes) {
        Question q = question;
        question = null;
        changed.run();
        if (q == null || !yes) {
            return;
        }
        if (q.decision == null) {
            q.action.run();
        } else if (stillFits(q.decision, orders.decide(q.decision.intent()))) {
            orders.submit(q.decision, System.nanoTime());
        }
    }

    /** Market orders cannot go out in extended hours, so one that waits for Send is dropped. */
    void extendedHours() {
        if (waiting() != null && waiting().request().type() == OrderRequest.Type.MARKET) {
            question = null;
            hint("Not sent: choose REG for market orders");
        }
    }

    private String prefix() {
        return live ? "LIVE: " : "";
    }
}
