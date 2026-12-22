package com.heuzey.genesis.schwab;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Stores secrets in the macOS login Keychain through the {@code security} tool.
 * Values go in on standard input, so they never show up in the process list.
 */
public final class KeychainSecretStore implements SecretStore {

    private static final int NOT_FOUND = 44;
    /** {@code security -i} reads lines into a fixed buffer, and hex doubles the length. */
    private static final int MAX_BYTES = 1800;

    private final String service;

    public KeychainSecretStore(String service) {
        this.service = service;
    }

    @Override
    public Optional<String> read(String name) throws IOException {
        Result r = run(List.of("find-generic-password", "-s", service, "-a", name, "-w"), null);
        if (r.exit == NOT_FOUND) {
            return Optional.empty();
        }
        if (r.exit != 0) {
            throw new IOException("Could not read '" + name + "' from the Keychain (code " + r.exit + ")");
        }
        return Optional.of(r.out.strip());
    }

    @Override
    public void write(String name, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) {
            throw new IOException("'" + name + "' is too long to store in the Keychain");
        }
        run(List.of("-i"), "add-generic-password -U -s " + service + " -a " + name
                + " -X " + HexFormat.of().formatHex(bytes) + "\n");
        // Interactive mode does not report failures reliably, so check the result.
        if (!read(name).equals(Optional.of(value))) {
            throw new IOException("Could not save '" + name + "' to the Keychain");
        }
    }

    @Override
    public void delete(String name) throws IOException {
        Result r = run(List.of("delete-generic-password", "-s", service, "-a", name), null);
        if (r.exit != 0 && r.exit != NOT_FOUND) {
            throw new IOException("Could not delete '" + name + "' from the Keychain (code " + r.exit + ")");
        }
    }

    private record Result(int exit, String out) {
    }

    private static Result run(List<String> args, String input) throws IOException {
        List<String> command = new java.util.ArrayList<>(List.of("/usr/bin/security"));
        command.addAll(args);
        Process p = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try (OutputStream in = p.getOutputStream()) {
            if (input != null) {
                in.write(input.getBytes(StandardCharsets.UTF_8));
            }
        }
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroy();
                throw new IOException("The Keychain did not answer");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while using the Keychain");
        }
        return new Result(p.exitValue(), out);
    }
}
