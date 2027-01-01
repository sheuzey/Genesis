package com.heuzey.genesis.sec;

import com.heuzey.genesis.facts.Dilution;
import com.heuzey.genesis.facts.Dilution.Reason;
import com.heuzey.genesis.facts.Dilution.Weight;
import com.heuzey.genesis.net.Json;
import com.heuzey.genesis.testing.FakeHttp;
import com.heuzey.genesis.testing.MemorySecretStore;
import com.heuzey.genesis.testing.TestClock;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class SecDilutionTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 5);

    private static Filing filing(String form, String day, String items) {
        return new Filing("0000000042-26-000001", Instant.parse(day + "T21:30:00Z"), form, items, "doc.htm");
    }

    private static List<String> signs(Filing... newestFirst) {
        return new Dilution(SecDilution.filed(List.of(newestFirst), 42, TODAY)).reasons().stream().map(r -> r.weight() + " " + r.brief()).toList();
    }

    @Test
    void findsOfferingsAndWhatMayBecomeOne() {
        assertEquals(List.of("HIGH OFFERING", "SOME RESALE", "SOME OPEN SHELF"),
                signs(filing("424B5", "2026-01-02", ""), filing("424B3", "2025-12-20", ""), filing("424B5", "2025-12-10", ""), filing("S-3/A", "2024-05-01", "")));
        assertEquals(List.of(), signs(filing("424B5", "2025-12-05", ""), filing("424B2", "2026-01-02", ""), filing("S-3", "2022-12-31", ""), filing("10-Q", "2026-01-02", "")));
        Reason first = SecDilution.filed(List.of(filing("424B5", "2026-01-02", "")), 42, TODAY).getFirst();
        assertEquals(LocalDate.of(2026, 1, 2), first.date());
        assertEquals(URI.create("https://www.sec.gov/Archives/edgar/data/42/000000004226000001/doc.htm"), first.document());
    }

    @Test
    void aWithdrawalMayBeAboutAnotherRegistration() {
        assertEquals(List.of("HIGH SALE PLANNED"), signs(filing("S-1", "2025-12-01", "")));
        Filing[] withdrew = {filing("RW", "2025-12-15", ""), filing("S-1", "2025-12-01", ""), filing("S-3", "2024-05-01", "")};
        assertEquals(List.of("HIGH SALE PLANNED", "SOME OPEN SHELF"), signs(withdrew));
        SecDilution.filed(List.of(withdrew), 42, TODAY).forEach(r -> assertTrue(r.text().endsWith(". It withdrew a registration (RW) on Dec 15, 2025, which may be this one"), r.text()));
        assertFalse(SecDilution.filed(List.of(filing("S-3", "2025-12-20", ""), filing("RW", "2025-12-15", "")), 42, TODAY).getFirst().text().contains("RW"), "one from before it");
        assertEquals(List.of("SOME OPEN SHELF"), signs(filing("S-3", "2025-12-20", ""), filing("RW", "2025-12-15", ""), filing("S-3", "2025-12-01", "")));
        assertEquals(List.of(), signs(filing("S-1", "2025-10-01", "")));
    }

    @Test
    void readsTheItemsOfReports() {
        assertEquals(List.of("SOME PRIVATE SALE", "SOME LISTING NOTICE"), signs(filing("8-K", "2025-12-20", "1.01,3.02,9.01"), filing("8-K", "2025-09-20", "3.01")));
        assertEquals(List.of(), signs(filing("8-K", "2025-11-20", "3.02"), filing("8-K", "2025-06-20", "3.01"), filing("8-K", "2025-12-20", "2.02")));
    }

    private static Reason cash(String has, String used) {
        return SecDilution.lowCash(SecDilution.newest(Json.MAPPER.readTree("{\"units\":{\"USD\":[" + has + "]}}")),
                used == null ? null : SecDilution.newest(Json.MAPPER.readTree("{\"units\":{\"USD\":[" + used + "]}}")), TODAY);
    }

    @Test
    void comparesTheCashWithWhatTheBusinessUses() {
        String has = "{\"end\":\"2025-06-30\",\"val\":9000000,\"filed\":\"2025-08-10\"},{\"end\":\"2025-09-30\",\"val\":2500000,\"filed\":\"2025-11-10\"}";
        // Nine months, and after it the last three of them.
        String used = "{\"start\":\"2025-01-01\",\"end\":\"2025-09-30\",\"val\":-9000000,\"filed\":\"2025-11-10\"},{\"start\":\"2025-07-01\",\"end\":\"2025-09-30\",\"val\":-10,\"filed\":\"2025-11-10\"}";
        Reason low = cash(has, used);
        assertEquals(Weight.SOME, low.weight());
        assertEquals("Had $2.5 million in cash on Sep 30, 2025, and its business used about $1.0 million a month. That lasts for about 2 months. It may have raised money since then", low.text());
        assertNull(low.document());
        assertNull(cash(has.replace("2500000", "25000000"), used), "enough");
        assertNull(cash(has, used.replace("-9000000", "9000000")), "it earns money");
        assertNull(cash(has, null));
        assertNull(cash("{\"end\":\"2024-09-30\",\"val\":1,\"filed\":\"2024-11-10\"}", used), "too old to say anything");
        assertTrue(cash("{\"end\":\"2025-09-30\",\"val\":120000,\"filed\":\"2025-11-10\"}", used).text().contains("$120,000 in cash"));
    }

    @Test
    void asksTheSecForBoth() throws Exception {
        Map<String, String> pages = new ConcurrentHashMap<>(Map.of("/files/company_tickers.json", "{\"0\":{\"cik_str\":42,\"ticker\":\"TEST\",\"title\":\"Test Co\"}}",
                "/submissions/CIK0000000042.json", "{\"filings\":{\"recent\":{\"accessionNumber\":[\"0000000042-26-000001\"],\"acceptanceDateTime\":[\"2026-01-02T21:30:00.000Z\"],"
                        + "\"form\":[\"424B5\"],\"items\":[\"\"],\"primaryDocument\":[\"doc.htm\"]},\"files\":[]}}",
                "/api/xbrl/companyconcept/CIK0000000042/us-gaap/CashCashEquivalentsRestrictedCashAndRestrictedCashEquivalents.json",
                "{\"units\":{\"USD\":[{\"end\":\"2025-09-30\",\"val\":1000000,\"filed\":\"2025-11-10\"}]}}",
                "/api/xbrl/companyconcept/CIK0000000042/us-gaap/NetCashProvidedByUsedInOperatingActivities.json",
                "{\"units\":{\"USD\":[{\"start\":\"2025-07-01\",\"end\":\"2025-09-30\",\"val\":-3000000,\"filed\":\"2025-11-10\"}]}}"));
        List<String> asked = new CopyOnWriteArrayList<>();
        int[] status = {200};
        try (FakeHttp http = new FakeHttp("/", x -> {
            asked.add(x.getRequestURI().getPath());
            String page = pages.get(x.getRequestURI().getPath());
            FakeHttp.answer(x, status[0] != 200 ? status[0] : page == null ? 404 : 200, page == null ? "" : page);
        })) {
            MemorySecretStore secrets = new MemorySecretStore();
            secrets.write(SecRest.CONTACT, "someone@example.com");
            SecRest rest = new SecRest(HttpClient.newHttpClient(), http.uri(), http.uri(), secrets);
            SecDilution dilution = new SecDilution(rest, new TestClock());
            assertEquals(List.of("OFFERING", "LOW CASH"), dilution.read("TEST").reasons().stream().map(Reason::brief).toList());
            assertNull(dilution.read("FUND"), "the SEC does not know it");
            int before = asked.size();
            dilution.read("TEST");
            assertEquals(before + 1, asked.size(), "the cash is only read once a day");

            status[0] = 429;
            assertThrows(IOException.class, () -> dilution.read("TEST"));
            assertThrows(IOException.class, () -> dilution.read("TEST"));
            assertEquals(before + 2, asked.size(), "after a refusal the SEC is left alone");
        }
    }

    /** What is found in the filings of a company if the SEC answers this about its cash, by the last part of the address. */
    private static Dilution read(String form, Map<String, String> cash, int otherwise) throws Exception {
        try (FakeHttp http = new FakeHttp("/", x -> {
            String path = x.getRequestURI().getPath();
            String page = path.endsWith("company_tickers.json") ? "{\"0\":{\"cik_str\":42,\"ticker\":\"TEST\",\"title\":\"Test Co\"}}"
                    : path.startsWith("/submissions") ? "{\"filings\":{\"recent\":{\"accessionNumber\":[\"0000000042-26-000001\"],\"acceptanceDateTime\":[\"2026-01-02T21:30:00.000Z\"],"
                    + "\"form\":[\"" + form + "\"],\"items\":[\"\"],\"primaryDocument\":[\"doc.htm\"]},\"files\":[]}}" : cash.get(path.substring(path.lastIndexOf('/') + 1).replace(".json", ""));
            FakeHttp.answer(x, page == null ? otherwise : 200, page == null ? "" : page);
        })) {
            MemorySecretStore secrets = new MemorySecretStore();
            secrets.write(SecRest.CONTACT, "someone@example.com");
            return new SecDilution(new SecRest(HttpClient.newHttpClient(), http.uri(), http.uri(), secrets), new TestClock()).read("TEST");
        }
    }

    private static String number(String end, long value, String start) {
        return "{\"units\":{\"USD\":[{" + (start.isEmpty() ? "" : "\"start\":\"" + start + "\",") + "\"end\":\"" + end + "\",\"val\":" + value + ",\"filed\":\"2025-11-10\"}]}}";
    }

    @Test
    void anOfferingIsThereAlsoWithoutTheCash() throws Exception {
        Dilution found = read("424B5", Map.of(), 500);
        assertEquals(List.of("OFFERING"), found.reasons().stream().map(Reason::brief).toList());
        assertTrue(found.missing().startsWith("Its cash could not be read: "), found.missing());
        assertEquals(List.of("OFFERING"), read("424B5", Map.of("CashAndCashEquivalentsAtCarryingValue", "{\"units\":{\"USD\":[{\"end\":\"soon\"}]}}"), 404).reasons().stream().map(Reason::brief).toList());
        // Nothing found in the filings alone is not "no sign".
        assertThrows(IOException.class, () -> read("10-Q", Map.of(), 500));
        assertEquals("", read("10-Q", Map.of(), 404).missing(), "it never reported its cash");
    }

    @Test
    void aCompanyCanChangeTheNameOfItsCash() throws Exception {
        String old = "CashAndCashEquivalentsAtCarryingValue";
        String other = "CashCashEquivalentsRestrictedCashAndRestrictedCashEquivalents";
        String used = "NetCashProvidedByUsedInOperatingActivities";
        Map<String, String> now = Map.of(old, number("2022-09-30", 80_000_000, ""), other, number("2025-09-30", 1_000_000, ""), used, number("2025-09-30", -3_000_000, "2025-07-01"));
        assertEquals(List.of("LOW CASH"), read("10-Q", now, 404).reasons().stream().map(Reason::brief).toList());
        Map<String, String> both = Map.of(old, number("2025-09-30", 80_000_000, ""), other, number("2025-09-30", 1_000_000, ""), used, number("2025-09-30", -3_000_000, "2025-07-01"));
        assertEquals(List.of(), read("10-Q", both, 404).reasons(), "the first name is the right one as long as it is used");
    }
}
