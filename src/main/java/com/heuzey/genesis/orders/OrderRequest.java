package com.heuzey.genesis.orders;

/** Everything that is sent for one order. The price is in {@link com.heuzey.genesis.feed.Px} units, 0 for a market order. */
public record OrderRequest(String symbol, Instruction instruction, Type type, long price, long shares, Hours hours) {

    public enum Type {
        LIMIT("LMT"), STOP("STP"), MARKET("MKT");

        private final String label;

        Type(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }
}
