package com.heuzey.genesis.ui;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.Clip;
import javax.sound.sampled.LineEvent;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleUnaryOperator;

/** Plays a sound that was computed, so there are no sound files. */
final class Sound {

    /** Samples in a second. */
    static final float RATE = 44_100;

    private final byte[] samples;
    private final long apart;
    private final String name;
    private final AtomicLong next = new AtomicLong(System.nanoTime());

    /** @param apart the least time from one start to the next, in nanoseconds. What comes sooner is left out */
    Sound(String name, byte[] samples, long apart) {
        this.name = name;
        this.samples = samples;
        this.apart = apart;
    }

    /** Returns at once and may be called from any thread. Without a sound output it does nothing. */
    void play() {
        long now = System.nanoTime();
        long earliest = next.get();
        if (now - earliest < 0 || !next.compareAndSet(earliest, now + apart)) {
            return;
        }
        Thread.ofPlatform().daemon().name(name).start(() -> {
            try {
                // Opened each time, so it follows a change of speakers or headphones.
                Clip clip = AudioSystem.getClip();
                clip.addLineListener(e -> {
                    if (e.getType() == LineEvent.Type.STOP) {
                        clip.close();
                    }
                });
                clip.open(new AudioFormat(RATE, 16, 1, true, false), samples, 0, samples.length);
                clip.start();
            } catch (Exception e) {
                // The window still says it.
            }
        });
    }

    /**
     * 16-bit samples, low byte first.
     *
     * @param wave from a time in seconds to a value between -1 and 1
     */
    static byte[] samples(double seconds, DoubleUnaryOperator wave) {
        int count = (int) (RATE * seconds);
        byte[] result = new byte[count * 2];
        for (int i = 0; i < count; i++) {
            int sample = (int) (wave.applyAsDouble(i / (double) RATE) * Short.MAX_VALUE);
            result[i * 2] = (byte) sample;
            result[i * 2 + 1] = (byte) (sample >> 8);
        }
        return result;
    }
}
