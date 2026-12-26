package com.heuzey.genesis.secrets;

import java.io.IOException;

/** A secret that is needed again and again. Reading the Keychain starts a program each time, so it is kept until {@link #forget}. */
public final class KeptSecret {

    private final SecretStore store;
    private final String name;
    private final String missing;
    private volatile String value;

    /** @param missing what to tell the user if it is not stored */
    public KeptSecret(SecretStore store, String name, String missing) {
        this.store = store;
        this.name = name;
        this.missing = missing;
    }

    public String get() throws IOException {
        String known = value;
        if (known == null) {
            known = store.read(name).orElseThrow(() -> new SecretStore.Missing(missing));
            value = known;
        }
        return known;
    }

    /** Reads it again the next time, because it may have changed. */
    public void forget() {
        value = null;
    }
}
