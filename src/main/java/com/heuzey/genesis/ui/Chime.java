package com.heuzey.genesis.ui;

/** A short bell for when an order fills. The sound is computed, so there is no sound file. */
public final class Chime {

    private static final double SECONDS = 1.4;
    private static final double PITCH = 1_568;
    /** Of each tone in the bell: its pitch compared with the lowest one, loudness, and seconds until it has faded to a third. */
    private static final double[][] TONES = {{1, 1, 0.40}, {2, 0.45, 0.28}, {2.76, 0.35, 0.16}, {5.4, 0.2, 0.06}};
    private static final double LOUDNESS = 0.5;
    /** An order that fills in many parts at once should ring once, not rattle. */
    private static final long APART = 250_000_000L;

    private final Sound sound = new Sound("chime", sound(), APART);

    /** Returns at once and may be called from any thread. Without a sound output it does nothing. */
    public void play() {
        sound.play();
    }

    static byte[] sound() {
        double most = 0;
        for (double[] tone : TONES) {
            most += tone[1];
        }
        double loudest = most;
        return Sound.samples(SECONDS, t -> {
            double value = 0;
            for (double[] tone : TONES) {
                value += tone[1] * Math.exp(-t / tone[2]) * Math.sin(2 * Math.PI * PITCH * tone[0] * t);
            }
            // Fading in and out for a moment avoids a click.
            return value / loudest * Math.min(1, Math.min(t / 0.002, (SECONDS - t) / 0.05)) * LOUDNESS;
        });
    }
}
