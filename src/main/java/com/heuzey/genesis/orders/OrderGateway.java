package com.heuzey.genesis.orders;

import java.time.Instant;
import java.util.Optional;
import java.util.Set;

/** Sends orders to a broker, real or simulated. Every call blocks, so never use it on the UI thread. */
public interface OrderGateway {

    sealed interface Result {
    }

    /** @param id the order's ID. A replaced order gets a new one. */
    record Accepted(String id) implements Result {
    }

    /** @param reason the broker's own words */
    record Rejected(String reason) implements Result {
    }

    /** No clear answer, such as a timeout. The order may or may not exist, so it must never be sent again. */
    record Unknown(String reason) implements Result {
    }

    Result place(OrderRequest request);

    Result replace(String id, OrderRequest request);

    Result cancel(String id);

    /**
     * Looks for an order whose answer was lost, whatever has become of it since.
     *
     * @param known orders that are already accounted for
     */
    Optional<String> find(OrderRequest request, Instant sentAt, Set<String> known) throws Exception;

    /** For view-only use, where nothing may be sent. */
    static OrderGateway none(String why) {
        return new OrderGateway() {
            @Override
            public Result place(OrderRequest request) {
                return new Rejected(why);
            }

            @Override
            public Result replace(String id, OrderRequest request) {
                return new Rejected(why);
            }

            @Override
            public Result cancel(String id) {
                return new Rejected(why);
            }

            @Override
            public Optional<String> find(OrderRequest request, Instant sentAt, Set<String> known) {
                return Optional.empty();
            }
        };
    }
}
