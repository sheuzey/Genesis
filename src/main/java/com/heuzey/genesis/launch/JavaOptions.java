package com.heuzey.genesis.launch;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What the user can choose about Java. Sizes are in megabytes, and only about Java's own memory: the graphics and the charts
 * take more.
 *
 * @param minimum what it takes at the start
 * @param target  what it tries to stay below
 * @param maximum what it never goes past
 * @param more    other options, each in one piece
 */
public record JavaOptions(long minimum, long target, long maximum, List<String> more) {

    /** The same as in build.gradle. */
    public static final JavaOptions USUAL = new JavaOptions(32, 256, 2048, List.of());
    /** With less, a few busy charts are too much. */
    static final long SMALLEST_MAXIMUM = 512;

    private static final Pattern SIZE = Pattern.compile("(-Xms|-Xmx|-XX:SoftMaxHeapSize=)(\\d+)([kmgt]?)", Pattern.CASE_INSENSITIVE);

    /** Options as text. Sizes among them count as sizes, and the last of each wins, as in Java. */
    public static JavaOptions of(List<String> options) {
        long minimum = USUAL.minimum;
        long target = USUAL.target;
        long maximum = USUAL.maximum;
        List<String> more = new ArrayList<>();
        for (String o : options) {
            Matcher m = SIZE.matcher(o);
            // A longer number is no size that any Mac has, and Java says so.
            if (!m.matches() || m.group(2).length() > 12) {
                more.add(o);
                continue;
            }
            long size = megabytes(Long.parseLong(m.group(2)), m.group(3));
            switch (m.group(1)) {
                case "-Xms" -> minimum = size;
                case "-Xmx" -> maximum = size;
                default -> target = size;
            }
        }
        return new JavaOptions(minimum, target, maximum, List.copyOf(more));
    }

    /** @param more as typed, with spaces between the options */
    public static JavaOptions of(long minimum, long target, long maximum, String more) {
        List<String> all = new ArrayList<>(new JavaOptions(minimum, target, maximum, List.of()).all());
        if (!more.isBlank()) {
            all.addAll(List.of(more.strip().split("\\s+")));
        }
        return of(all);
    }

    private static long megabytes(long n, String unit) {
        return switch (unit.toLowerCase(Locale.ROOT)) {
            case "k" -> n / 1024;
            case "m" -> n;
            case "g" -> n * 1024;
            case "t" -> n * 1024 * 1024;
            default -> n / (1024 * 1024);
        };
    }

    /** Every option, also the usual sizes. */
    List<String> all() {
        return options(true);
    }

    /** Only what differs from the usual, so that a later version can bring better sizes. */
    List<String> changed() {
        return options(false);
    }

    private List<String> options(boolean all) {
        List<String> result = new ArrayList<>();
        if (all || minimum != USUAL.minimum) {
            result.add("-Xms" + minimum + "m");
        }
        if (all || target != USUAL.target) {
            result.add("-XX:SoftMaxHeapSize=" + target + "m");
        }
        if (all || maximum != USUAL.maximum) {
            result.add("-Xmx" + maximum + "m");
        }
        result.addAll(more);
        return result;
    }

    /**
     * What is wrong with these, as far as that shows without starting Java, or null.
     *
     * @param installed the memory of this Mac
     */
    public String problem(long installed) {
        if (minimum > target) {
            return "The minimum cannot be more than the target";
        }
        if (target > maximum) {
            return "The target cannot be more than the maximum";
        }
        if (maximum < SMALLEST_MAXIMUM) {
            return "Genesis needs a maximum of at least " + SMALLEST_MAXIMUM + " MB";
        }
        if (maximum > installed) {
            return "This Mac has " + installed / 1024 + " GB";
        }
        return more.stream().filter(o -> !o.startsWith("-")).findFirst()
                .map(o -> "\"" + o + "\" is no option. Each starts with a dash and has no spaces").orElse(null);
    }
}
