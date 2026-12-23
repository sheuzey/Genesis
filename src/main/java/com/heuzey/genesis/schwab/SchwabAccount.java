package com.heuzey.genesis.schwab;

import tools.jackson.databind.JsonNode;

import java.io.IOException;

/** The one Schwab account in use. Reading and ordering share it, so they can never point at different accounts. */
public final class SchwabAccount {

    private final SchwabRest rest;
    private String number;
    private String hash;
    private boolean old;

    public SchwabAccount(SchwabRest rest) {
        this.rest = rest;
    }

    /** Schwab's stand-in for the account number, asked for once. */
    synchronized String hash() throws IOException, InterruptedException {
        if (hash == null || old) {
            JsonNode accounts = rest.accountNumbers();
            if (accounts.size() != 1) {
                throw new IOException("Genesis needs exactly one Schwab account, but this login has " + accounts.size());
            }
            String found = accounts.path(0).path("hashValue").asString("");
            if (found.isEmpty()) {
                throw new IOException("Schwab gave no account");
            }
            number = accounts.path(0).path("accountNumber").asString("");
            hash = found;
            old = false;
        }
        return hash;
    }

    /** For a new login, which can be for another account. {@link #hide} still knows the old one until then. */
    public synchronized void forget() {
        old = true;
    }

    /** Takes the account out of a text from Schwab before it is shown or logged. */
    synchronized String hide(String text) {
        String result = hash == null ? text : text.replace(hash, "(account)");
        return number == null || number.isEmpty() ? result : result.replace(number, "(account)");
    }
}
