package com.heuzey.genesis.launch;

import com.heuzey.genesis.net.WholeFile;
import com.sun.management.HotSpotDiagnosticMXBean;
import com.sun.management.OperatingSystemMXBean;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Keeps the options that the user chose for Java. They count from the next launch on.
 *
 * <p>They are in {@code java.options}, one on each line, and {@code ./gradlew run} reads them from there. The Mac app
 * cannot: its launcher only knows the {@code Genesis.cfg} inside the app, or one in the user's folder instead of that. So
 * this writes one there, a copy of the app's own with these options at its end, where they win.
 */
public final class JavaSettings {

    private static final String OPTION = "java-options=";
    private static final long MEGA = 1024 * 1024;
    private static final long PATIENCE = 15;

    private final Path file;
    private final Path config;
    /** The one inside the app, or null if this does not run as a Mac app. */
    private final Path original;
    /** Other options that this launch may have started with. */
    private final List<String> before;

    /** @param folder where the app keeps its own files */
    public JavaSettings(Path folder) {
        this(folder, inside(System.getProperty("jpackage.app-path")));
    }

    JavaSettings(Path folder, Path original) {
        file = folder.resolve("java.options");
        config = folder.resolve("Genesis.cfg");
        this.original = original;
        before = chosen().more();
    }

    /** @param launcher Genesis.app/Contents/MacOS/Genesis, or null */
    private static Path inside(String launcher) {
        return launcher == null ? null : Path.of(launcher).resolveSibling("../app/Genesis.cfg").normalize();
    }

    /** The memory of this Mac, in megabytes. */
    public static long installed() {
        return ((OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean()).getTotalMemorySize() / MEGA;
    }

    /** What the next launch will use. */
    public JavaOptions chosen() {
        try {
            return JavaOptions.of(Files.readAllLines(file).stream().map(String::strip).filter(l -> !l.isEmpty() && !l.startsWith("#")).toList());
        } catch (IOException e) {
            return JavaOptions.USUAL;
        }
    }

    /** The sizes that count right now. */
    public JavaOptions running() {
        HotSpotDiagnosticMXBean java = ManagementFactory.getPlatformMXBean(HotSpotDiagnosticMXBean.class);
        return new JavaOptions(size(java, "InitialHeapSize"), size(java, "SoftMaxHeapSize"), size(java, "MaxHeapSize"), List.of());
    }

    private static long size(HotSpotDiagnosticMXBean java, String name) {
        return Long.parseLong(java.getVMOption(name).getValue()) / MEGA;
    }

    /** Whether something else is chosen than what this launch started with. */
    public boolean needsRestart() {
        JavaOptions next = chosen();
        JavaOptions now = running();
        Set<String> gone = new HashSet<>(before);
        next.more().forEach(gone::remove);
        return next.minimum() != now.minimum() || next.target() != now.target() || next.maximum() != now.maximum() || !gone.isEmpty()
                || !ManagementFactory.getRuntimeMXBean().getInputArguments().containsAll(next.more());
    }

    /**
     * Keeps these for the next launch, but only if Java starts with them: if it did not, Genesis would not open any more, and
     * nobody could change them back here. Takes a moment.
     *
     * @throws IOException with the reason, if they are not kept
     */
    public synchronized void save(JavaOptions options) throws IOException, InterruptedException {
        String problem = options.problem(installed());
        if (problem != null) {
            throw new IOException(problem);
        }
        tryOut(options.all());
        List<String> changed = options.changed();
        if (changed.isEmpty()) {
            Files.deleteIfExists(file);
        } else {
            WholeFile.write(file, "# Java starts with these from the next launch of Genesis on. Written by Genesis.\n" + String.join("\n", changed) + "\n");
        }
        sync();
    }

    /** Brings the launcher's file up to date. An update of the app can change what it is made from, so this runs at every launch. */
    public synchronized void sync() throws IOException {
        if (original == null) {
            return;
        }
        List<String> changed = chosen().changed();
        if (changed.isEmpty()) {
            Files.deleteIfExists(config);
            return;
        }
        List<String> lines = new ArrayList<>(Files.readAllLines(original));
        int end = lines.size();
        while (end > 0 && !lines.get(end - 1).startsWith(OPTION)) {
            end--;
        }
        lines.addAll(end, changed.stream().map(o -> OPTION + o).toList());
        String text = String.join("\n", lines) + "\n";
        if (!Files.exists(config) || !Files.readString(config).equals(text)) {
            WholeFile.write(config, text);
        }
    }

    /** Starts a second Java with these options, and has it do nothing. */
    private static void tryOut(List<String> options) throws IOException, InterruptedException {
        List<String> command = new ArrayList<>(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-XX:+UseZGC"));
        command.addAll(options);
        String module = JavaCheck.class.getModule().getName();
        String modules = System.getProperty("jdk.module.path");
        if (module == null) {
            command.addAll(List.of("-cp", System.getProperty("java.class.path"), JavaCheck.class.getName()));
        } else {
            // In the Mac app the modules are part of its Java, so there is no path to them.
            command.addAll(modules == null ? List.of() : List.of("-p", modules));
            command.addAll(List.of("-m", module + "/" + JavaCheck.class.getName()));
        }
        Process java = new ProcessBuilder(command).redirectErrorStream(true).start();
        try {
            java.getOutputStream().close();
            CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> read(java), Thread::startVirtualThread);
            String said = output.get(PATIENCE, TimeUnit.SECONDS);
            if (!java.waitFor(PATIENCE, TimeUnit.SECONDS) || java.exitValue() != 0 || !said.contains(JavaCheck.STARTED)) {
                throw new IOException("Not saved, because Java does not start with these: " + reason(said));
            }
        } catch (TimeoutException | ExecutionException e) {
            throw new IOException("Not saved, because Java does not start with these within " + PATIENCE + " seconds");
        } finally {
            java.destroyForcibly();
        }
    }

    private static String read(Process java) {
        try (var in = java.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static String reason(String said) {
        return said.lines().map(l -> l.replaceFirst("^(Error|Error occurred during initialization of VM):? ?", "").strip()).filter(l -> !l.isEmpty())
                .findFirst().orElse("no reason given");
    }
}
