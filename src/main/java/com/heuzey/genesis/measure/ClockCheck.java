package com.heuzey.genesis.measure;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** How far this Mac's clock is off. A delay compares it with the clock of the sender. */
final class ClockCheck {

    private ClockCheck() {
    }

    /** One sentence for the report. */
    static String offset() throws InterruptedException {
        try {
            Process p = new ProcessBuilder("/usr/bin/sntp", "time.apple.com").redirectErrorStream(true).start();
            if (p.waitFor(6, TimeUnit.SECONDS)) {
                Matcher found = Pattern.compile("([+-]\\d+\\.\\d+) \\+/- (\\d+\\.\\d+)")
                        .matcher(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
                if (found.find()) {
                    return String.format(Locale.US, "Clock check: Apple's time is %+.1f ms from this Mac's, give or take %.1f ms. "
                            + "Add this to the delays to correct them.",
                            Double.parseDouble(found.group(1)) * 1000, Double.parseDouble(found.group(2)) * 1000);
                }
            } else {
                p.destroy();
            }
        } catch (IOException e) {
            // Reported below.
        }
        return "Clock check failed, so delays may include an unknown clock error.";
    }
}
