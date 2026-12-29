package com.heuzey.genesis.alpaca;

import com.heuzey.genesis.feed.FeedEvent;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.HaltTracker;
import com.heuzey.genesis.feed.Px;
import com.heuzey.genesis.net.Arrival;
import com.heuzey.genesis.net.Json;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** With messages as Alpaca sent them on 2026-12-28. */
class AlpacaMessagesTest {

    private final HaltTracker tracker = new HaltTracker();

    private boolean halt(String type, String time, String rest) {
        return AlpacaMessages.halt(tracker, type, Json.MAPPER.readTree("{\"T\":\"" + type + "\",\"t\":\"2026-12-28T" + time + "Z\"," + rest + "}"));
    }

    private static long px(String price) {
        return Px.of(new BigDecimal(price));
    }

    @Test
    void aHaltThatIsRepeatedWithoutItsReasonStaysAVolatilityPause() {
        halt("l", "14:30:41", "\"u\":23.14,\"d\":20.94");
        assertTrue(halt("s", "14:30:56.476", "\"sc\":\"2\",\"sm\":\"Trading Halt\",\"rc\":\"M\",\"rm\":\"Limit Up-Limit Down (LULD) Trading Pause\""));
        assertTrue(halt("i", "14:30:56.476", "\"p\":23.14"));
        Halt pause = tracker.halt();
        assertEquals(px("24.30"), pause.price(Halt.Mark.REOPEN_HIGH));

        String repeated = "\"sc\":\"2\",\"sm\":\"Trading Halt\",\"rc\":\" \",\"rm\":\"\"";
        assertFalse(halt("s", "14:30:56.476", repeated));
        assertFalse(halt("s", "14:31:01.476", repeated));
        assertEquals(pause, tracker.halt());

        assertTrue(halt("s", "14:35:56.476", "\"sc\":\"3\",\"sm\":\"Resume\",\"rc\":\" \",\"rm\":\"\""));
        assertFalse(tracker.halt().isOn());
    }

    @Test
    void aHaltWithoutAReasonIsStillShown() {
        assertTrue(halt("s", "14:31:01.476", "\"sc\":\"2\",\"sm\":\"Trading Halt\",\"rc\":\" \",\"rm\":\"\""));
        assertEquals(Halt.Phase.HALTED, tracker.halt().phase());
    }

    @Test
    void theSamePriceFiveMinutesLaterMakesThePauseLonger() {
        halt("l", "14:33:20", "\"u\":3.6,\"d\":2.94");
        halt("s", "14:33:31.473", "\"sc\":\"P\",\"sm\":\"Volatility Trading Pause\",\"rc\":\"LUDP\",\"rm\":\"Volatility Trading Pause\"");
        halt("i", "14:33:31.473", "\"p\":2.94");
        assertEquals(px("2.79"), tracker.halt().price(Halt.Mark.REOPEN_LOW));
        assertTrue(halt("i", "14:38:31.473", "\"p\":2.94"));
        assertEquals(1, tracker.halt().extensions());
        assertEquals(Instant.parse("2026-12-28T14:43:31.473Z"), tracker.halt().earliest());
    }

    private static FeedEvent parse(String type, String rest) {
        return AlpacaMessages.parse(type, Json.MAPPER.readTree("{\"T\":\"" + type + "\",\"S\":\"SPY\"," + rest + "}"), Arrival.now());
    }

    @Test
    void readsTheSharesAndTheTimeOfAQuote() {
        FeedEvent.Quote q = (FeedEvent.Quote) parse("q", "\"bx\":\"P\",\"bp\":738.41,\"bs\":120,\"ax\":\"T\",\"ap\":738.44,\"as\":280,\"c\":[\"R\"],\"z\":\"B\",\"t\":\"2026-12-28T18:47:15.903172363Z\"");
        assertEquals(120, q.bidSize());
        assertEquals(280, q.askSize());
        assertEquals(Instant.parse("2026-12-28T18:47:15.903172363Z"), q.time());
    }

    @Test
    void someTradesDoNotSetTheLastPrice() {
        for (String c : List.of("\" \"", "\"@\",\"F\"", "\"@\",\"T\"", "\"@\",\"O\"")) {
            assertTrue(trade(c).setsLast(), c);
        }
        // An odd lot, a price derived from another one, an average price, and a late report.
        for (String c : List.of("\" \",\"F\",\"I\"", "\" \",\"4\",\"B\"", "\"@\",\"4\",\"W\"", "\"@\",\"Z\"")) {
            assertFalse(trade(c).setsLast(), c);
        }
    }

    private static FeedEvent.Trade trade(String conditions) {
        return (FeedEvent.Trade) parse("t", "\"i\":1,\"x\":\"Q\",\"p\":344.56,\"s\":40,\"c\":[" + conditions + "],\"z\":\"C\",\"t\":\"2026-12-28T18:47:16Z\"");
    }
}
