package com.heuzey.genesis.testing;

import com.heuzey.genesis.secrets.SecretStore;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

public final class MemorySecretStore implements SecretStore {

    public final Map<String, String> values = new ConcurrentHashMap<>();
    /** How often something was looked up. */
    public final AtomicInteger reads = new AtomicInteger();

    @Override
    public Optional<String> read(String name) {
        reads.incrementAndGet();
        return Optional.ofNullable(values.get(name));
    }

    @Override
    public void write(String name, String value) {
        values.put(name, value);
    }

    @Override
    public void delete(String name) {
        values.remove(name);
    }

    /** As after a login just now. */
    public void logInToSchwab(String access) {
        Instant now = Instant.now();
        write("schwab-tokens", "{\"access\":\"" + access + "\",\"refresh\":\"REFRESHTOKEN\",\"accessExpires\":"
                + now.plusSeconds(1800).toEpochMilli() + ",\"loginAt\":" + now.toEpochMilli() + "}");
    }
}
