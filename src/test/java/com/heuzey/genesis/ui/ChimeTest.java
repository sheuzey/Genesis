package com.heuzey.genesis.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Checks the sound without playing it. */
class ChimeTest {

    private static int peak(byte[] sound, double from, double to) {
        int most = 0;
        for (int i = (int) (from * Chime.RATE); i < (int) (to * Chime.RATE); i++) {
            most = Math.max(most, Math.abs((short) (sound[i * 2] & 0xff | sound[i * 2 + 1] << 8)));
        }
        return most;
    }

    @Test
    void ringsAtOnceAndFadesWithoutAClick() {
        byte[] sound = Chime.sound();
        assertEquals(0, sound[0]);
        assertTrue(peak(sound, 0, 0.02) > 8_000, "the strike is loud enough");
        assertTrue(peak(sound, 0, 1.4) < 20_000, "but far from distorting");
        assertTrue(peak(sound, 0.5, 0.52) < peak(sound, 0, 0.02) / 3);
        assertTrue(peak(sound, 1.399, 1.4) < 30);
    }
}
