package com.heuzey.genesis.facts;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The shares that are sold short. Brokers report them twice a month, and that comes out about ten days later.
 *
 * @param daysToCover how many usual days of trading it would take to buy them all back, or null if nobody said
 */
public record Shorts(long shares, LocalDate asOf, BigDecimal daysToCover) {
}
