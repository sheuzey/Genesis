package com.heuzey.genesis.scanner;

import com.heuzey.genesis.testing.FakeHttp;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.http.HttpClient;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ListedStocksTest {

    private static String line(String symbol, String name, String fund, String test) {
        return "Y|" + symbol + "|" + name + "|Q|S|" + fund + "|100|" + test + "||" + symbol + "|" + symbol + "|N\r\n";
    }

    @Test
    void keepsTheCommonStocks() {
        String text = "Nasdaq Traded|Symbol|Security Name|Listing Exchange|Market Category|ETF|Round Lot Size|Test Issue|Financial Status|CQS Symbol|NASDAQ Symbol|NextShares\r\n"
                + line("AAPL", "Apple Inc. - Common Stock", "N", "N") + line("BRK.B", "Berkshire Hathaway Inc. New Common Stock", "N", "N")
                + line("SPY", "SPDR S&P 500", "Y", "N") + line("ZVZZT", "NASDAQ TEST STOCK", "N", "Y") + line("ABCW", "Abc Corp. - Warrant", "N", "N")
                + line("ABR$D", "Arbor Realty Trust 6.375% Series D Preferred", "N", "N") + line("EPD", "Enterprise Products Partners L.P. Common Units", "N", "N")
                + line("SPCU", "Blank Check Corp - Units", "N", "N") + line("WNW", "Meiwu Technology Company Limited - Ordinary Shares", "N", "N")
                + "N|OFF|Off Exchange Inc.|Q|S|N|100|N||OFF|OFF|N\r\nFile Creation Time: 1231202621:31||||||\r\n";
        assertEquals(Map.of("AAPL", "Apple Inc.", "BRK/B", "Berkshire Hathaway Inc. New", "EPD", "Enterprise Products Partners L.P.", "WNW", "Meiwu Technology Company Limited"),
                ListedStocks.parse(text));
    }

    @Test
    void anAnswerWithoutStocksIsAFailure() throws Exception {
        try (FakeHttp http = new FakeHttp("/", x -> FakeHttp.answer(x, 200, "<html>Maintenance</html>"))) {
            assertThrows(IOException.class, () -> new ListedStocks(HttpClient.newHttpClient(), http.uri()).read());
        }
    }
}
