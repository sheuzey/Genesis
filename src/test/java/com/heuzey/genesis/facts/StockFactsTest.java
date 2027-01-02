package com.heuzey.genesis.facts;

import com.heuzey.genesis.facts.StockFacts.Fact;
import com.heuzey.genesis.facts.StockFacts.State;
import com.heuzey.genesis.secrets.SecretStore;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Queue;

import static org.junit.jupiter.api.Assertions.*;

class StockFactsTest {

    private static final Shares SHARES = new Shares(5, LocalDate.of(2026, 1, 2));

    private final Queue<Runnable> waiting = new ArrayDeque<>();
    private Exception failure;
    private Shares answer = SHARES;
    private int asked;
    private final StockFacts facts = new StockFacts(s -> {
        asked++;
        if (failure != null) {
            throw failure;
        }
        return answer;
    }, null, null, null, waiting::add);

    private void answerAll() {
        while (!waiting.isEmpty()) {
            waiting.remove().run();
        }
    }

    @Test
    void readsInTheBackgroundAndOnlyOnce() {
        assertEquals(State.LOADING, facts.shares("TEST").state());
        facts.shares("TEST");
        assertEquals(1, waiting.size());
        answerAll();
        assertEquals(new Fact<>(State.KNOWN, SHARES, ""), facts.shares("TEST"));
        answerAll();
        assertEquals(1, asked);
        assertEquals(State.NOTHING, facts.shorts("TEST").state(), "no source");
        facts.retry();
        assertEquals(State.LOADING, facts.shares("TEST").state());
    }

    @Test
    void saysWhatIsMissing() {
        answer = null;
        facts.shares("TEST");
        answerAll();
        assertEquals(State.NOTHING, facts.shares("TEST").state());
        failure = new SecretStore.Missing("Add a key");
        facts.shares("OTHER");
        answerAll();
        assertEquals(new Fact<>(State.UNUSED, null, "Add a key"), facts.shares("OTHER"));
        failure = new IOException("no connection");
        facts.shares("THIRD");
        answerAll();
        assertEquals(new Fact<>(State.FAILED, null, "no connection"), facts.shares("THIRD"));
        assertEquals(0, waiting.size(), "it waits before it tries again");
    }
}
