package com.heuzey.genesis.facts;

import java.net.URI;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

/**
 * Signs that a company sells new shares or may soon do so, which often ends a run. Without any it can still happen: not all
 * is in the filings that are read here, and nobody says how many shares an open offering has left.
 *
 * @param reasons the worst first, and of those the newest
 * @param missing what could not be read, or empty
 */
public record Dilution(List<Reason> reasons, String missing) {

    public Dilution(List<Reason> reasons) {
        this(reasons, "");
    }

    public enum Weight {
        /** An offering happened lately. */
        HIGH,
        /** The company has what it takes to sell shares, or needs the money. */
        SOME
    }

    /**
     * @param brief    in two or three words
     * @param text     a whole sentence
     * @param date     when it was filed, or the day that it is about
     * @param document the filing, or null
     */
    public record Reason(Weight weight, String brief, String text, LocalDate date, URI document) {
    }

    public Dilution {
        reasons = reasons.stream().sorted(Comparator.comparing(Reason::weight).thenComparing(Reason::date, Comparator.reverseOrder())).toList();
    }

    /** The worst sign, or null if none was found. That does not mean that there is no risk. */
    public Reason worst() {
        return reasons.isEmpty() ? null : reasons.getFirst();
    }
}
