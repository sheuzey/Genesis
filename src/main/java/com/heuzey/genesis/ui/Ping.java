package com.heuzey.genesis.ui;

/** Two short rising notes, for when a stock starts to run. They sound like neither the {@link Chime} nor the {@link Alarm}. */
public final class Ping {

    private static final double[] PITCHES = {784, 1_175};
    private static final double NOTE = 0.11;
    private static final double LOUDNESS = 0.28;
    /** At the opening many stocks start at once. */
    private static final long APART = 2_000_000_000L;

    private final Sound sound = new Sound("ping", sound(), APART);

    /** Returns at once and may be called from any thread. Without a sound output it does nothing. */
    public void play() {
        sound.play();
    }

    static byte[] sound() {
        return Sound.samples(NOTE * PITCHES.length, t -> {
            int note = Math.min(PITCHES.length - 1, (int) (t / NOTE));
            double within = t - note * NOTE;
            // Each note fades in and out, or it would click.
            return Math.sin(2 * Math.PI * PITCHES[note] * t) * Math.clamp(Math.min(within, NOTE - within) / 0.015, 0, 1) * LOUDNESS;
        });
    }
}
