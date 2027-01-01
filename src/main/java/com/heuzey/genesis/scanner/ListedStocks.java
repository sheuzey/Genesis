package com.heuzey.genesis.scanner;

import com.heuzey.genesis.feed.ShareClass;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/** The common stocks of all US exchanges, from the list that Nasdaq publishes each day for everyone. */
public final class ListedStocks {

    public static final URI LIST = URI.create("https://www.nasdaqtrader.com/dynamic/symdir/nasdaqtraded.txt");

    private static final Pattern SYMBOL = Pattern.compile("[A-Z]{1,5}(\\.[A-Z])?");
    /** What is no common stock. The units of a partnership are, and so are the shares of foreign companies. */
    private static final Pattern OTHER = Pattern.compile("\\b(Warrants?|Rights?|Preferred|Preference|Notes?|Debentures?|Subunits?|(?<!Common |Partnership |Partner )Units?)\\b", Pattern.CASE_INSENSITIVE);
    /** What follows the name of the company. */
    private static final Pattern KIND = Pattern.compile("( - |,? (Class [A-Z] )?(Common|Ordinary|American Depositary|Capital|Subordinate|Depositary) ).*|,? Class [A-Z]$");

    private final HttpClient http;
    private final URI list;

    public ListedStocks(HttpClient http, URI list) {
        this.http = http;
        this.list = list;
    }

    /** The name of each company, by symbol. */
    public Map<String, String> read() throws IOException, InterruptedException {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(list).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofString());
        Map<String, String> all = r.statusCode() == 200 ? parse(r.body()) : Map.of();
        if (all.isEmpty()) {
            throw new IOException("Nasdaq did not send its list of stocks (HTTP " + r.statusCode() + ")");
        }
        return all;
    }

    /** A line has: traded, symbol, name, exchange, category, whether it is a fund, round lot, whether it is a test, and more. */
    static Map<String, String> parse(String text) {
        Map<String, String> all = new TreeMap<>();
        for (String line : text.split("\\R")) {
            String[] part = line.split("\\|", -1);
            if (part.length > 7 && part[0].equals("Y") && part[5].equals("N") && part[7].equals("N") && SYMBOL.matcher(part[1]).matches() && !OTHER.matcher(part[2]).find()) {
                all.put(ShareClass.withSlash(part[1]), KIND.matcher(part[2].strip()).replaceFirst("").strip());
            }
        }
        return all;
    }
}
