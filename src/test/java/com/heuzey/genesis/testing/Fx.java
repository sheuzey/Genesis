package com.heuzey.genesis.testing;

import javafx.application.Platform;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** JavaFX for tests of views. It starts once for all test classes in the same process. */
public final class Fx {

    private Fx() {
    }

    public static void start() {
        try {
            Platform.startup(() -> {
            });
        } catch (IllegalStateException e) {
            // Another test class was first.
        }
        // Otherwise it ends for good once a test closes the only window.
        Platform.setImplicitExit(false);
    }

    /** Runs something on the UI thread and waits for it. */
    public static void run(Runnable action) throws Exception {
        CompletableFuture<Void> done = new CompletableFuture<>();
        Platform.runLater(() -> {
            try {
                action.run();
                done.complete(null);
            } catch (Throwable e) {
                done.completeExceptionally(e);
            }
        });
        done.get(10, TimeUnit.SECONDS);
    }
}
