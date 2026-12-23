package com.heuzey.genesis.schwab;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Logs in to Schwab through the browser, one attempt at a time. The password goes to Schwab's own page only.
 * The answer arrives by itself, or the user pastes the address the browser could not open.
 */
public final class SchwabLogin {

    @FunctionalInterface
    public interface Browser {
        void open(URI page) throws IOException;
    }

    private record Attempt(String state, CompletableFuture<String> code) {
    }

    private static final Duration PATIENCE = Duration.ofMinutes(5);

    private final SchwabAuth auth;
    private final int port;
    private final Browser browser;
    private volatile Attempt attempt;

    public SchwabLogin(SchwabAuth auth, Browser browser) {
        this(auth, URI.create(SchwabAuth.CALLBACK).getPort(), browser);
    }

    SchwabLogin(SchwabAuth auth, int port, Browser browser) {
        this.auth = auth;
        this.port = port;
        this.browser = browser;
    }

    /**
     * Opens the browser and waits for the answer, so never call it on the UI thread. An earlier attempt ends.
     *
     * @throws java.util.concurrent.CancellationException after {@link #cancel}
     */
    public Tokens login() throws IOException, InterruptedException {
        String state = SchwabAuth.newState();
        URI page = auth.authorizeUrl(state);
        Attempt mine = new Attempt(state, new CompletableFuture<>());
        synchronized (this) {
            cancel();
            attempt = mine;
        }
        CallbackServer server = null;
        try {
            try {
                server = new CallbackServer(port, state);
                server.code().thenAccept(mine.code::complete);
            } catch (Exception e) {
                // The address can still be pasted.
            }
            if (!mine.code.isCancelled()) {
                browser.open(page);
            }
            return auth.exchange(mine.code.get(PATIENCE.toSeconds(), TimeUnit.SECONDS));
        } catch (TimeoutException e) {
            throw new IOException("No answer from Schwab after " + PATIENCE.toMinutes() + " minutes");
        } catch (ExecutionException e) {
            throw new IOException("The login did not finish");
        } finally {
            if (server != null) {
                server.close();
            }
        }
    }

    /** Takes the full address the browser ended on. Throws with the reason if it is not the answer to this login. */
    public void paste(String address) throws IOException {
        Attempt a = attempt;
        if (a == null || a.code.isDone()) {
            throw new IOException("Start the login first");
        }
        a.code.complete(SchwabAuth.codeFrom(address.strip(), a.state));
    }

    public void cancel() {
        Attempt a = attempt;
        if (a != null) {
            a.code.cancel(true);
        }
    }
}
