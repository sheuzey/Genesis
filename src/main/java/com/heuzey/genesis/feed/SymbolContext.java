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

    /** The listener gets null when the symbol is cleared. */
    public void onChange(Consumer<String> listener) {
        listeners.add(listener);
    }

    /**
     * Loads a symbol, or reloads the current one. Blank text clears it. A share class can be typed as BRK.B or BRK/B.
     * Returns false if the text cannot be a stock symbol.
     */
    public boolean load(String text) {
        String s = text == null ? "" : ShareClass.withSlash(text.strip().toUpperCase(Locale.ROOT));
        if (s.isEmpty()) {
            if (symbol != null) {
                symbol = null;
                listeners.forEach(l -> l.accept(null));
            }
            return true;
        }
        if (!s.matches("[A-Z]{1,8}(/[A-Z]{1,3})?")) {
            return false;
        }
        symbol = s;
        listeners.forEach(l -> l.accept(s));
        return true;
    }
}
