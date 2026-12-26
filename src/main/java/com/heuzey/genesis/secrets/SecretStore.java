package com.heuzey.genesis.secrets;

import com.heuzey.genesis.net.ServiceException;

import java.io.IOException;
import java.util.Optional;

/** Holds API keys and tokens. */
public interface SecretStore {

    /** Something has to be entered first. */
    final class Missing extends ServiceException {
        public Missing(String message) {
            super(message, true);
        }
    }

    Optional<String> read(String name) throws IOException;

    default String require(String name) throws IOException {
        return read(name).orElseThrow(() -> new Missing("No '" + name + "' stored"));
    }

    default boolean has(String... names) throws IOException {
        for (String name : names) {
            if (read(name).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    void write(String name, String value) throws IOException;

    void delete(String name) throws IOException;
}
