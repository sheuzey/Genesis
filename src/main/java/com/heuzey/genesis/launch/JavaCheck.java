package com.heuzey.genesis.launch;

/** Does nothing but start, to find out whether Java takes some options. */
public final class JavaCheck {

    static final String STARTED = "GENESIS CAN START";

    private JavaCheck() {
    }

    public static void main(String[] args) {
        System.out.println(STARTED);
    }
}
