package com.heuzey.genesis.facts;

import java.time.LocalDate;

/**
 * The shares that anyone can trade, without those of insiders and other holders who keep theirs.
 *
 * @param asOf a share sale after that day is not in it
 */
public record Shares(long free, LocalDate asOf) {
}
