package com.heuzey.genesis.ui;

/** Four short tones, low and high in turn, for when a stock gets close to a halt. They sound nothing like the {@link Chime}. */
public final class Alarm {

    private static final double[] PITCHES = {660, 880, 660, 880};
    private static final double TONE = 0.13;
    private static final double LOUDNESS = 0.3;
    /** Several ladders can show the same stock, and a price can go back and forth. */
    private static final long APART = 3_000_000_000L;

    private final Sound sound = new Sound("alarm", sound(), APART);

    /** Returns at once. Without a sound output it does nothing. */
    public void play() {
        sound.play();
    }

    static byte[] sound() {
        return Sound.samples(TONE * PITCHES.length, t -> {
            int tone = Math.min(PITCHES.length - 1, (int) (t / TONE));
            double within = t - tone * TONE;
            double wave = Math.sin(2 * Math.PI * PITCHES[tone] * t) + 0.3 * Math.sin(6 * Math.PI * PITCHES[tone] * t);
            // Each tone fades in and out, or it would click.
            return wave / 1.3 * Math.clamp(Math.min(within, TONE - within) / 0.012, 0, 1) * LOUDNESS;
        });
    }
}
