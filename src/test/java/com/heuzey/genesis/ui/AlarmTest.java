package com.heuzey.genesis.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the two sounds without playing them. */
class AlarmTest {

    @Test
    void isShortAndNeverTooLoud() {
        check(Alarm.sound(), 0.52);
        check(Ping.sound(), 0.22);
    }

    private static void check(byte[] sound, double seconds) {
        assertEquals(seconds, sound.length / 2 / Sound.RATE, 0.001);
        int most = 0;
        int step = 0;
        int before = 0;
        for (int i = 0; i < sound.length; i += 2) {
            int value = (short) (sound[i] & 0xff | sound[i + 1] << 8);
            most = Math.max(most, Math.abs(value));
            step = Math.max(step, Math.abs(value - before));
            before = value;
        }
        assertTrue(most > 6_000 && most < 12_000, "loudness " + most);
        assertTrue(step < 3_000, "a jump would click: " + step);
    }
}
