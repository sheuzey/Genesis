package com.heuzey.genesis.ui;

import com.sun.management.OperatingSystemMXBean;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.util.Locale;

/**
 * How much processor time and memory the app uses, counted as Activity Monitor does. All windows are one
 * process, so there is one number for all of them. Used on the UI thread only; a reading takes microseconds.
 */
final class ResourceUse {

    // From <sys/resource.h>: proc_pid_rusage fills a rusage_info_v0.
    private static final int RUSAGE_INFO_V0 = 0;
    private static final int INFO_SIZE = 96;
    private static final int FOOTPRINT = 72;

    private final OperatingSystemMXBean system = (OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
    private final MethodHandle usage = find();
    private final MemorySegment info = Arena.ofAuto().allocate(INFO_SIZE, 8);
    private final int pid = (int) ProcessHandle.current().pid();
    private long lastCpu = -1;
    private long lastTime;
    private double cpu = Double.NaN;
    private long memory;

    /** @param now in nanoseconds */
    void read(long now) {
        long used = system.getProcessCpuTime();
        if (lastCpu >= 0 && used >= 0 && now > lastTime) {
            cpu = 100.0 * (used - lastCpu) / (now - lastTime);
        }
        lastCpu = used;
        lastTime = now;
        memory = footprint();
    }

    /** Percent of one processor core, so it can pass 100. Shows a dash until there are two readings. */
    String cpu() {
        return Double.isNaN(cpu) ? "–" : String.format(Locale.US, "%.0f%%", cpu);
    }

    String memory() {
        return bytes(memory);
    }

    static String bytes(long bytes) {
        double mega = bytes / 1048576.0;
        return mega < 999.5 ? String.format(Locale.US, "%.0f MB", mega) : String.format(Locale.US, "%.2f GB", mega / 1024);
    }

    long footprint() {
        if (usage != null) {
            try {
                if ((int) usage.invokeExact(pid, RUSAGE_INFO_V0, info) == 0) {
                    return info.get(ValueLayout.JAVA_LONG, FOOTPRINT);
                }
            } catch (Throwable e) {
                // Falls through to what Java knows by itself, which leaves out the graphics.
            }
        }
        MemoryMXBean java = ManagementFactory.getMemoryMXBean();
        return java.getHeapMemoryUsage().getCommitted() + java.getNonHeapMemoryUsage().getCommitted();
    }

    /** Null on anything but macOS. */
    private static MethodHandle find() {
        Linker linker = Linker.nativeLinker();
        return linker.defaultLookup().find("proc_pid_rusage")
                .map(f -> linker.downcallHandle(f, FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT,
                        ValueLayout.JAVA_INT, ValueLayout.ADDRESS)))
                .orElse(null);
    }
}
