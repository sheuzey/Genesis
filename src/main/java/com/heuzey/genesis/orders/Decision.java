package com.heuzey.genesis.orders;

import com.heuzey.genesis.feed.AccountFeed.Side;

/**
 * What an {@link Intent} comes to right now.
 *
 * @param request     the exact order, or null if none could be worked out
 * @param blocked     why it may not be sent, or null if it may
 * @param mustConfirm ask first, even with Auto Send on
 * @param crosses     true for a limit order that should fill at once
 * @param waits       true if it cannot fill until the market opens
 */
public record Decision(Intent intent, OrderRequest request, String blocked, boolean mustConfirm, boolean crosses, boolean waits) {

    static Decision blocked(Intent intent, String why) {
        return new Decision(intent, null, why, false, false, false);
    }

    public boolean allowed() {
        return blocked == null;
    }

    /** Such as "BUY +100 LMT EXT". A limit that crosses the market says MKTBL. */
    public String label() {
        if (request == null) {
            return "";
        }
        String sign = request.instruction().side() == Side.BUY ? "+" : "-";
        String type = crosses ? "MKTBL LMT" : request.type().label();
        String hours = request.hours() == Hours.EXT ? " EXT" : request.type() == OrderRequest.Type.STOP ? " REG" : "";
        return request.instruction().label() + " " + sign + request.shares() + " " + type + hours + (waits ? " WAITS FOR OPEN" : "");
    }
}
