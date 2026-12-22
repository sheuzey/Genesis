package com.heuzey.genesis.orders;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;

/** Appends every request and answer to a file for the day. It is never given tokens or account numbers. */
public final class OrderLog {

    /** Keeps nothing. */
    public static final OrderLog NONE = new OrderLog(null);

    private final Path folder;

    public OrderLog(Path folder) {
        this.folder = folder;
    }

    synchronized void write(String line) {
        if (folder == null) {
            return;
        }
        try {
            Files.createDirectories(folder);
            Files.writeString(folder.resolve("orders-" + LocalDate.now() + ".log"),
                    Instant.now() + " " + line.replaceAll("\\R", " ") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("Could not write the order log: " + e.getClass().getSimpleName());
        }
    }
}
