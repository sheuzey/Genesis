package com.heuzey.genesis.net;

import java.time.Duration;

/** An open stream of a provider, whatever it runs over. */
public interface LiveStream extends AutoCloseable {

    /** Asks the server for a sign of life, if it does not send one by itself. */
    void ping();

    /** How long since anything arrived. */
    Duration silence();

    @Override
    void close();
}
