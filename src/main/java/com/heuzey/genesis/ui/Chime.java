package com.heuzey.genesis.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;
import java.util.concurrent.atomic.AtomicLong;

/** A short bell for when an order fills. The sound is computed, so there is no sound file. */
public final class Chime {

    static final float RATE = 44_100;
    private static final double SECONDS = 1.4;
    private static final double PITCH = 1_568;
    /** Of each tone in the bell: its pitch compared with the lowest one, loudness, and seconds until it has faded to a third. */
    private static final double[][] TONES = {{1, 1, 0.40}, {2, 0.45, 0.28}, {2.76, 0.35, 0.16}, {5.4, 0.2, 0.06}};
    private static final double LOUDNESS = 0.5;
    /** An order that fills in many parts at once should ring once, not rattle. */
    private static final long APART = 250_000_000L;

    private final byte[] sound = sound();
    private final AtomicLong next = new AtomicLong(System.nanoTime());

    /** Returns at once and may be called from any thread. Without a sound output it does nothing. */
    public void play() {
        long now = System.nanoTime();
        long earliest = next.get();
        if (now - earliest < 0 || !next.compareAndSet(earliest, now + APART)) {
            return;
        }
        Thread.ofPlatform().daemon().name("chime").start(() -> {
            try {
                // Opened each time, so it follows a change of speakers or headphones.
                Clip clip = AudioSystem.getClip();
                clip.addLineListener(e -> {
                    if (e.getType() == LineEvent.Type.STOP) {
                        clip.close();
                    }
                });
                clip.open(new AudioFormat(RATE, 16, 1, true, false), sound, 0, sound.length);
                clip.start();
            } catch (Exception e) {
                // The message on the ladder still says it.
            }
        });
    }

    /** 16-bit samples, low byte first. */
    static byte[] sound() {
        int count = (int) (RATE * SECONDS);
        double most = 0;
        for (double[] tone : TONES) {
            most += tone[1];
        }
        byte[] result = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            double t = i / RATE;
            double value = 0;
            for (double[] tone : TONES) {
                value += tone[1] * Math.exp(-t / tone[2]) * Math.sin(2 * Math.PI * PITCH * tone[0] * t);
            }
            // Fading in and out for a moment avoids a click.
            double edge = Math.min(1, Math.min(t / 0.002, (SECONDS - t) / 0.05));
            int sample = (int) (value / most * edge * LOUDNESS * Short.MAX_VALUE);
            result[i * 2] = (byte) sample;
            result[i * 2 + 1] = (byte) (sample >> 8);
        }
        return result;
    }
}
