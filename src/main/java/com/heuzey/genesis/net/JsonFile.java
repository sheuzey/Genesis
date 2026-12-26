package com.heuzey.genesis.net;

import tools.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** A small file that the app keeps its own data in, as one JSON object. */
public final class JsonFile {

    private final Path path;

    public JsonFile(Path path) {
        this.path = path;
    }

    /** Empty if there is no file, or if it is damaged. A damaged one is kept beside it, because the next change would overwrite it. */
    public ObjectNode read() {
        if (!Files.exists(path)) {
            return Json.MAPPER.createObjectNode();
        }
        try {
            if (Json.MAPPER.readTree(Files.readString(path)) instanceof ObjectNode o) {
                return o;
            }
        } catch (IOException | RuntimeException e) {
            // Handled below.
        }
        try {
            Files.move(path, beside(".damaged"), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            // Then there is nothing left to keep.
        }
        return Json.MAPPER.createObjectNode();
    }

    /** Written beside it and then moved, so a crash cannot leave half a file. */
    public void write(ObjectNode content) throws IOException {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path fresh = beside(".new");
        Files.writeString(fresh, content.toPrettyString());
        Files.move(fresh, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }

    private Path beside(String ending) {
        return path.resolveSibling(path.getFileName() + ending);
    }
}
