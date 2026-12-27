package com.heuzey.genesis.launch;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class JavaSettingsTest {

    /** As jpackage writes it. */
    private static final String ORIGINAL = """
            [Application]
            app.mainmodule=com.heuzey.genesis/com.heuzey.genesis.GenesisApp

            [JavaOptions]
            java-options=-Djpackage.app-version=1.0.0
            java-options=-Xmx2g
            """;

    @TempDir
    private Path folder;
    private Path original;
    private JavaSettings settings;

    @BeforeEach
    void start() throws IOException {
        original = Files.writeString(Files.createDirectory(folder.resolve("app")).resolve("Genesis.cfg"), ORIGINAL);
        settings = new JavaSettings(folder, original);
    }

    private Path config() {
        return folder.resolve("Genesis.cfg");
    }

    private Path file() {
        return folder.resolve("java.options");
    }

    @Test
    void theUsualSizesAreThoseOfTheBuild() throws IOException {
        String build = Files.readString(Path.of("build.gradle"));
        for (String size : List.of("'-Xms32m'", "'-XX:SoftMaxHeapSize=256m'", "'-Xmx2g'")) {
            assertTrue(build.contains(size), size);
        }
        assertEquals(new JavaOptions(32, 256, 2048, List.of()), JavaOptions.USUAL);
    }

    @Test
    void whatIsSavedComesBackAndGoesToTheLauncher() throws Exception {
        assertEquals(JavaOptions.USUAL, settings.chosen());
        JavaOptions wanted = JavaOptions.of(64, 256, 1024, " -XX:ZUncommitDelay=60   -Dsome=thing ");
        settings.save(wanted);
        assertEquals(wanted, settings.chosen());
        assertEquals(wanted, new JavaSettings(folder, null).chosen());
        assertEquals(List.of("-Xms64m", "-Xmx1024m", "-XX:ZUncommitDelay=60", "-Dsome=thing"),
                Files.readAllLines(file()).stream().filter(l -> !l.startsWith("#")).toList());
        assertEquals(ORIGINAL + """
                java-options=-Xms64m
                java-options=-Xmx1024m
                java-options=-XX:ZUncommitDelay=60
                java-options=-Dsome=thing
                """, Files.readString(config()));
        assertTrue(settings.needsRestart());

        settings.save(JavaOptions.USUAL);
        assertFalse(Files.exists(file()));
        assertFalse(Files.exists(config()));
        assertEquals(JavaOptions.USUAL, settings.chosen());
    }

    @ParameterizedTest
    @ValueSource(strings = {"-XX:NoSuchOption=1", "-XX:+UseG1GC", "-version", "hello", "-cp"})
    void whatJavaDoesNotStartWithIsNotSaved(String bad) throws Exception {
        settings.save(JavaOptions.of(64, 256, 2048, ""));
        String before = Files.readString(config());
        IOException e = assertThrows(IOException.class, () -> settings.save(JavaOptions.of(64, 256, 2048, bad)));
        assertFalse(e.getMessage().isBlank());
        assertEquals(before, Files.readString(config()));
        assertEquals(List.of(), settings.chosen().more());
    }

    @Test
    void anUpdateOfTheAppReachesTheLauncher() throws Exception {
        settings.save(JavaOptions.of(64, 256, 2048, ""));
        Files.writeString(original, ORIGINAL.replace("1.0.0", "1.1.0"));
        settings.sync();
        assertEquals(ORIGINAL.replace("1.0.0", "1.1.0") + "java-options=-Xms64m\n", Files.readString(config()));
    }

    @Test
    void withoutTheMacAppOnlyTheOptionsAreWritten() throws Exception {
        JavaSettings run = new JavaSettings(folder, null);
        run.save(JavaOptions.of(64, 256, 2048, ""));
        assertTrue(Files.exists(file()));
        assertFalse(Files.exists(config()));
    }

    @Test
    void sizesInEveryUnitAndTheLastOneCounts() {
        assertEquals(new JavaOptions(64, 1024, 4096, List.of("-Xlog:gc")),
                JavaOptions.of(List.of("-Xms1g", "-Xlog:gc", "-Xms65536K", "-XX:SoftMaxHeapSize=1073741824", "-Xmx4G")));
        assertEquals(new JavaOptions(32, 256, 8192, List.of()), JavaOptions.of(32, 256, 2048, "-Xmx8g"));
    }

    @ParameterizedTest
    @CsvSource({"512, 256, 2048, minimum", "32, 4096, 2048, target", "32, 256, 256, at least", "32, 256, 65536, This Mac has 36 GB"})
    void sizesThatCannotWork(long minimum, long target, long maximum, String says) {
        String problem = new JavaOptions(minimum, target, maximum, List.of()).problem(36_864);
        assertTrue(problem != null && problem.contains(says), problem);
    }

    @Test
    void sizesThatCan() {
        assertNull(JavaOptions.USUAL.problem(8_192));
        assertNull(new JavaOptions(512, 512, 512, List.of("-Xlog:gc")).problem(8_192));
    }
}
