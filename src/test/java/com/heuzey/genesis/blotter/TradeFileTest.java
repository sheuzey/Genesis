package com.heuzey.genesis.blotter;

import com.heuzey.genesis.feed.BookedTrades.Trade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.*;

class TradeFileTest {

    /** What Chronicles accepts in StatementParser and Cells. */
    private static final Pattern FEE_ROW = Pattern.compile("(\\d{2}/\\d{2}/\\d{2}),(\\d{2}:\\d{2}:\\d{2}),TRD,(BOT|SOLD) ([+-]\\d+) (\\S+) @([\\d.]+),(-?[\\d.]+),(-?[\\d.]+)");
    private static final Pattern FILL_ROW = Pattern.compile("(\\d{2}/\\d{2}/\\d{2}) (\\d{2}:\\d{2}:\\d{2}),(BUY|SELL),([+-]\\d+),(TO OPEN|TO CLOSE|),([^,]+),(STOCK|ETF),([\\d.]+)");

    private static Trade trade(String at, String symbol, int shares, String price, Boolean opens, String commission, String fees) {
        return new Trade(Instant.parse(at), symbol, false, BigDecimal.valueOf(shares).setScale(1), new BigDecimal(price), opens, new BigDecimal(commission), new BigDecimal(fees));
    }

    @Test
    void writesWhatChroniclesReads() {
        assertEquals("""
                Cash Balance
                DATE,TIME,TYPE,DESCRIPTION,Misc Fees,Commissions & Fees
                01/05/26,09:30:01,TRD,BOT +100 TEST @10.05,0,0
                01/05/26,09:30:01,TRD,BOT +100 TEST @10.05,0,0
                01/05/26,16:12:40,TRD,SOLD -200 TEST @10.2045,-0.06,-1.25

                Account Trade History
                Exec Time,Side,Qty,Pos Effect,Symbol,Type,Price
                01/05/26 09:30:01,BUY,+100,TO OPEN,TEST,STOCK,10.05
                01/05/26 09:30:01,BUY,+100,TO OPEN,TEST,STOCK,10.05
                01/05/26 16:12:40,SELL,-200,TO CLOSE,TEST,STOCK,10.2045
                """, TradeFile.of(List.of(
                trade("2026-01-05T14:30:01Z", "TEST", 100, "10.0500", true, "0.0", "0.0"),
                trade("2026-01-05T14:30:01Z", "TEST", 100, "10.05", true, "0", "0"),
                trade("2026-01-05T21:12:40Z", "TEST", -200, "10.2045", false, "-1.25", "-0.06"))));
    }

    /** Chronicles finds the fee of a fill by time, side, shares, symbol and price, so both rows must say the same. */
    @Test
    void everyFillHasItsFeeRow() {
        List<Trade> trades = List.of(
                // Before the market opens, and in summer.
                trade("2026-07-06T08:00:00Z", "AAAA", -500, "0.123456789", true, "0", "-0.0100004"),
                trade("2026-07-06T23:59:59Z", "AAAA", 500, "0.1", false, "0", "0.02"),
                trade("2026-07-07T03:30:00Z", "BR.B", 1, "1200", null, "0", "0"));
        String[] parts = TradeFile.of(trades).split("\n\n");
        List<String> fees = parts[0].lines().skip(2).toList();
        List<String> fills = parts[1].lines().skip(2).toList();
        assertEquals(3, fees.size());
        assertEquals(3, fills.size());
        for (int i = 0; i < 3; i++) {
            Matcher fee = FEE_ROW.matcher(fees.get(i));
            Matcher fill = FILL_ROW.matcher(fills.get(i));
            assertTrue(fee.matches(), fees.get(i));
            assertTrue(fill.matches(), fills.get(i));
            assertEquals(List.of(fee.group(1), fee.group(2), fee.group(3).equals("BOT") ? "BUY" : "SELL", fee.group(4), fee.group(5), fee.group(6)),
                    List.of(fill.group(1), fill.group(2), fill.group(3), fill.group(4), fill.group(6), fill.group(8)));
            assertTrue(new BigDecimal(fee.group(7)).scale() <= 6 && new BigDecimal(fill.group(8)).scale() <= 6);
        }
        assertEquals("07/06/26 04:00:00,SELL,-500,TO OPEN,AAAA,STOCK,0.123457", fills.getFirst());
        assertEquals("07/06/26 23:30:00,BUY,+1,,BR/B,STOCK,1200", fills.getLast());
        assertTrue(fees.get(1).endsWith(",0.02,0"), "money back stays a plus");
    }

    @Test
    void saysWhatIsAFund() {
        Trade t = new Trade(Instant.parse("2026-01-05T15:00:00Z"), "FUND", true, BigDecimal.ONE, BigDecimal.TEN, true, BigDecimal.ZERO, BigDecimal.ZERO);
        assertTrue(TradeFile.of(List.of(t)).endsWith("01/05/26 10:00:00,BUY,+1,TO OPEN,FUND,ETF,10\n"));
    }

    @ParameterizedTest
    @CsvSource({
            // A Wednesday
            "2026-12-30, 1, 2026-12-30", "2026-12-30, 2, 2026-12-29",
            // Over Christmas and a weekend
            "2026-12-30, 5, 2026-12-23",
            // On a weekend, a holiday and a Monday
            "2026-12-27, 1, 2026-12-24", "2027-01-01, 1, 2026-12-31", "2027-01-04, 2, 2026-12-31"})
    void countsTradingDays(LocalDate today, int days, LocalDate first) {
        assertEquals(first, TradeFile.first(today, days));
    }

    @Test
    void namesTheFileAfterItsDays() {
        assertEquals("Genesis trades 2026-01-05.csv", TradeFile.name(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 5)));
        assertEquals("Genesis trades 2026-01-05 to 2026-01-09.csv", TradeFile.name(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 1, 9)));
    }
}
