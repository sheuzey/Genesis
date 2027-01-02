package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Halt;

/**
 * A stock that is halted, or was until a few minutes ago.
 *
 * @param name the company, or empty
 */
public record Halted(String symbol, String name, Halt halt) {
}
