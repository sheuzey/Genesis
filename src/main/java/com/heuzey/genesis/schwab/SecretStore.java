package com.heuzey.genesis.schwab;

import java.io.IOException;
import java.util.Optional;

/** Holds API keys and tokens. */
public interface SecretStore {

    Optional<String> read(String name) throws IOException;

    void write(String name, String value) throws IOException;

    void delete(String name) throws IOException;
}
