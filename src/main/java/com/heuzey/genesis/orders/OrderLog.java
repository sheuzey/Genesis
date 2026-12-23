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
    public static final OrderLog NONE = new OrderLog(null, "");

    private final Path folder;
    private final String name;

    /** @param name starts the file names, to keep real and simulated orders apart */
    public OrderLog(Path folder, String name) {
        this.folder = folder;
        this.name = name;
    }

    synchronized void write(String line) {
        if (folder == null) {
            return;
        }
        try {
            Files.createDirectories(folder);
            Files.writeString(folder.resolve(name + "-" + LocalDate.now() + ".log"),
                    Instant.now() + " " + line.replaceAll("\\R", " ") + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            System.err.println("Could not write the order log: " + e.getClass().getSimpleName());
        }
    }
}
