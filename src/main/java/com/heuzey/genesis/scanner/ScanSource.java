package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.Headline;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;

/** Where the scanner gets its numbers. All are by symbol, and every call may block. */
public interface ScanSource {

    /** All common stocks. The scanner asks once for each day. */
    Map<String, Listing> listings(LocalDate day) throws Exception;

    /** Those that traded on this day. */
    Map<String, Traded> traded(Collection<String> symbols, LocalDate day) throws Exception;

    /** The shares that traded on this day, for the few stocks of which {@link #traded} does not know it. */
    Map<String, Long> volumes(Collection<String> symbols, LocalDate day) throws Exception;

    /** The newest article about each stock since this moment, without those that list many stocks. */
    Map<String, Headline> news(Collection<String> symbols, Instant since) throws Exception;
}
