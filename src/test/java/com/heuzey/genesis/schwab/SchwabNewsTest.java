package com.heuzey.genesis.schwab;

import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.net.Json;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SchwabNewsTest {

    private static final Instant ARRIVED = Instant.ofEpochSecond(1_767_700_000);

    private static Headline read(String json) {
        return SchwabNews.headline(Json.MAPPER.readTree(json), ARRIVED);
    }

    @Test
    void readsAHeadlineWithItsStory() {
        assertEquals(new Headline("H1", Instant.ofEpochMilli(1_767_623_460_000L), "TEST & Co. reports results", "GlobeNewswire", "First.\n\nSecond.",
                        List.of("TEST", "OTHER")),
                read("""
                        {"key":"TEST","1":1767623460000,"2":"H1","3":"A","4":"TEST &amp; Co.\\nreports results","5":"S1","6":["Technology"],
                         "7":["TEST","OTHER"],"8":false,"9":"GlobeNewswire","10":"<p>First.</p><p>Second.</p>","11":"en-US"}"""));
    }

    @Test
    void whatIsMissingDoesNotHideTheHeadline() {
        Headline h = read("{\"key\":\"TEST\",\"4\":\"Only this\",\"7\":\"TEST, OTHER\"}");
        assertEquals("Only this", h.title());
        assertEquals(ARRIVED, h.time());
        assertEquals("", h.story());
        assertEquals("", h.source());
        assertEquals(List.of("TEST", "OTHER"), h.symbols());
        assertFalse(h.id().isEmpty());
        assertNull(read("{\"key\":\"TEST\",\"2\":\"H1\",\"3\":\"D\"}"));
    }

    @Test
    void markupGoesAndTextStays() {
        assertEquals("a < b and 3 > 2", SchwabNews.plain("a < b and 3 > 2"));
        assertEquals("One\nTwo & \"three\"", SchwabNews.plain("<style>p { color: red }</style><div>One<br/>Two&nbsp;&amp; &quot;<a href=\"x\">three</a>&quot;</div>"));
        assertEquals("A\n\nB", SchwabNews.plain("A\r\n \n\n\n  B  "));
        assertEquals("&lt;", SchwabNews.plain("&amp;lt;"));
    }
}
