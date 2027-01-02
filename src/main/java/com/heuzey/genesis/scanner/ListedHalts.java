package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.FeedInfo;
import com.heuzey.genesis.feed.Halt;
import com.heuzey.genesis.feed.HaltCodes;
import com.heuzey.genesis.feed.ShareClass;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The halts of all US exchanges, from the list that Nasdaq publishes for everyone and renews each minute. It also has those
 * from before Genesis started, which Alpaca does not send.
 */
public final class ListedHalts implements HaltList.Source {

    public static final URI LIST = URI.create("https://www.nasdaqtrader.com/rss.aspx?feed=tradehalts");

    private static final String SYMBOL = "[A-Z]{1,5}([./][A-Z])?";
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy", Locale.US);

    private final HttpClient http;
    private final URI list;

    public ListedHalts(HttpClient http, URI list) {
        this.http = http;
        this.list = list;
    }

    @Override
    public List<Halted> read() throws IOException, InterruptedException {
        HttpResponse<byte[]> r = http.send(HttpRequest.newBuilder(list).timeout(Duration.ofSeconds(20)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        if (r.statusCode() != 200) {
            throw new IOException("Nasdaq answered HTTP " + r.statusCode());
        }
        return parse(new ByteArrayInputStream(r.body()));
    }

    /** One for each halt, so a stock can be there many times. All are on as far as this says, also if the time of the reopening is over. */
    static List<Halted> parse(InputStream xml) throws IOException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        List<Halted> all = new ArrayList<>();
        try {
            XMLStreamReader in = factory.createXMLStreamReader(xml);
            Map<String, String> item = null;
            while (in.hasNext()) {
                int event = in.next();
                if (event == XMLStreamConstants.START_ELEMENT) {
                    if (in.getLocalName().equals("item")) {
                        item = new HashMap<>();
                    } else if (item != null) {
                        item.put(in.getLocalName(), in.getElementText().strip());
                    }
                } else if (event == XMLStreamConstants.END_ELEMENT && in.getLocalName().equals("item") && item != null) {
                    add(item, all);
                    item = null;
                }
            }
        } catch (XMLStreamException e) {
            throw new IOException("Nasdaq sent a list of halts that cannot be read");
        }
        return all;
    }

    private static void add(Map<String, String> item, List<Halted> to) {
        String symbol = item.getOrDefault("IssueSymbol", "");
        Instant since = time(item, "HaltDate", "HaltTime");
        if (since == null || !symbol.matches(SYMBOL)) {
            return;
        }
        String code = item.getOrDefault("ReasonCode", "");
        Halt halt = new Halt(Halt.Phase.HALTED, reason(code), HaltCodes.isVolatility(code), since,
                time(item, "ResumptionDate", "ResumptionTradeTime"), 0, List.of());
        to.add(new Halted(ShareClass.withSlash(symbol), item.getOrDefault("IssueName", ""), halt));
    }

    /**
     * Most codes are those of the tapes, but not the ones with a single letter: on the tapes D says that the news is out, and in
     * this list that the security is deleted. So here they only count if Nasdaq's own table has them.
     */
    private static String reason(String code) {
        return code.equals("D") ? "Removed from its exchange" : code.isEmpty() ? "" : code.length() == 1 && !HaltCodes.isVolatility(code) ? "Code " + code
                : HaltCodes.reason(code, "Code " + code);
    }

    /** Null if one of the two is empty or cannot be read. */
    private static Instant time(Map<String, String> item, String date, String time) {
        try {
            return LocalDate.parse(item.getOrDefault(date, ""), DATE).atTime(LocalTime.parse(item.getOrDefault(time, ""))).atZone(FeedInfo.MARKET).toInstant();
        } catch (DateTimeException e) {
            return null;
        }
    }
}
