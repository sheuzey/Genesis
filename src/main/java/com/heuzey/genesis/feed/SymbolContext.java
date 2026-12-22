package com.heuzey.genesis.feed;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Consumer;

/** Owns the active symbol, so every view always shows the same one. Used on the UI thread only. */
public final class SymbolContext {

    private final List<Consumer<String>> listeners = new ArrayList<>();
    private String symbol;

    public Optional<String> symbol() {
        return Optional.ofNullable(symbol);
    }

    public void onChange(Consumer<String> listener) {
        listeners.add(listener);
    }

    /** Loads a symbol, or reloads the current one. Returns false if the text cannot be a stock symbol. */
    public boolean load(String text) {
        String s = text == null ? "" : text.strip().toUpperCase(Locale.ROOT);
        if (!s.matches("[A-Z]{1,8}([./][A-Z]{1,3})?")) {
            return false;
        }
        symbol = s;
        listeners.forEach(l -> l.accept(s));
        return true;
    }
}
