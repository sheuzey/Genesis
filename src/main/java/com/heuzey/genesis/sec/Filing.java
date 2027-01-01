package com.heuzey.genesis.sec;

import com.heuzey.genesis.feed.Headline;
import com.heuzey.genesis.feed.Headline.Kind;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * One document that a company, or someone who owns its stock, sent to the SEC.
 *
 * @param number   the SEC's number for it, such as 0000320193-26-000123
 * @param time     when the SEC took it. It is public from then on
 * @param form     such as 8-K. A correction ends with /A
 * @param items    what an 8-K is about, such as 2.02,9.01
 * @param document the main file, or empty
 */
record Filing(String number, Instant time, String form, String items, String document) {

    private static final Map<String, String> FORMS = Map.ofEntries(
            Map.entry("8-K", "Current report"), Map.entry("10-Q", "Quarterly report"), Map.entry("10-K", "Annual report"),
            Map.entry("6-K", "Report of a foreign company"), Map.entry("20-F", "Annual report"), Map.entry("40-F", "Annual report"),
            Map.entry("NT 10-Q", "Quarterly report will be late"), Map.entry("NT 10-K", "Annual report will be late"),
            Map.entry("S-1", "Registers shares for sale"), Map.entry("F-1", "Registers shares for sale"),
            Map.entry("S-3", "Registers securities for later sale"), Map.entry("S-3ASR", "Registers securities for later sale"),
            Map.entry("F-3", "Registers securities for later sale"), Map.entry("S-4", "Registers shares for a merger"),
            Map.entry("EFFECT", "Registration takes effect"), Map.entry("RW", "Withdraws a registration"), Map.entry("FWP", "Offering terms"),
            Map.entry("SC 13D", "Stake above 5%, active owner"), Map.entry("SCHEDULE 13D", "Stake above 5%, active owner"),
            Map.entry("SC 13G", "Stake above 5%, passive owner"), Map.entry("SCHEDULE 13G", "Stake above 5%, passive owner"),
            Map.entry("SC TO-T", "Tender offer"), Map.entry("SC TO-I", "Tender offer for own shares"), Map.entry("SC 14D9", "Answer to a tender offer"),
            Map.entry("DEF 14A", "Proxy statement"), Map.entry("PRE 14A", "Preliminary proxy statement"), Map.entry("DEFA14A", "More proxy material"),
            Map.entry("DEFM14A", "Proxy statement for a merger"), Map.entry("PREM14A", "Preliminary proxy statement for a merger"),
            Map.entry("25", "Removal from an exchange"), Map.entry("25-NSE", "Removal from an exchange"), Map.entry("15-12G", "Ends its reports to the SEC"),
            Map.entry("8-A12B", "Lists securities on an exchange"), Map.entry("3", "New insider"), Map.entry("4", "Insider trade"),
            Map.entry("5", "Insider trades of the year"), Map.entry("144", "Planned insider sale"), Map.entry("13F-HR", "Its stock holdings"),
            Map.entry("S-8", "Registers shares for employees"), Map.entry("11-K", "Employee stock plan report"), Map.entry("SD", "Conflict minerals report"),
            Map.entry("ARS", "Annual report to shareholders"), Map.entry("UPLOAD", "Letter from the SEC"), Map.entry("CORRESP", "Letter to the SEC"));

    private static final Map<String, String> ITEMS = Map.ofEntries(
            Map.entry("1.01", "Material agreement"), Map.entry("1.02", "End of a material agreement"), Map.entry("1.03", "Bankruptcy"),
            Map.entry("1.05", "Cybersecurity incident"), Map.entry("2.01", "Acquisition or sale completed"), Map.entry("2.02", "Results"),
            Map.entry("2.03", "New debt"), Map.entry("2.04", "Debt due early"), Map.entry("2.05", "Restructuring costs"), Map.entry("2.06", "Write-down"),
            Map.entry("3.01", "Delisting notice"), Map.entry("3.02", "Unregistered share sale"), Map.entry("3.03", "Change to shareholder rights"),
            Map.entry("4.01", "New auditor"), Map.entry("4.02", "Earlier results not reliable"), Map.entry("5.01", "Change of control"),
            Map.entry("5.02", "Change of directors or officers"), Map.entry("5.03", "Change to the bylaws"), Map.entry("5.07", "Shareholder votes"),
            Map.entry("7.01", "Investor information"), Map.entry("8.01", "Other events"));

    /** Seldom of interest, and there are many. */
    private static final Set<String> MINOR = Set.of("3", "4", "5", "144", "S-8", "S-8 POS", "11-K", "SD", "ARS", "UPLOAD", "CORRESP", "NO ACT", "CERT",
            "CERTNYS", "PX14A6G", "PX14A6N", "IRANNOTICE", "13F-HR", "13F-NT", "10-D", "X-17A-5");

    /** Without the mark of a correction. */
    String base() {
        return form.endsWith("/A") ? form.substring(0, form.length() - 2) : form;
    }

    /** An offering document. A bank files thousands a year for notes that have nothing to do with its stock. */
    boolean isProspectus() {
        return base().startsWith("424B") || base().equals("FWP");
    }

    /** The document on the SEC's site. */
    URI link(int company) {
        String folder = SecRest.SITE + "/Archives/edgar/data/" + company + "/" + number.replace("-", "") + "/";
        return URI.create(folder + (document.matches("[\\w./-]+") ? document : number + "-index.htm"));
    }

    Headline headline(String symbol, int company) {
        boolean minor = MINOR.contains(base()) || base().startsWith("N-") || base().startsWith("497") || base().startsWith("ABS-");
        return new Headline("sec-" + number, time, title(), "SEC", "", List.of(symbol),
                link(company), minor ? Kind.MINOR : Kind.FILING);
    }

    /** Such as "Results; Investor information (8-K)". */
    private String title() {
        List<String> about = new ArrayList<>();
        for (String item : items.split(",")) {
            if (ITEMS.containsKey(item.strip())) {
                about.add(ITEMS.get(item.strip()));
            }
        }
        String text = !about.isEmpty() ? String.join("; ", about) : base().startsWith("424B") ? "Prospectus" : FORMS.getOrDefault(base(), "Filing");
        String name = base().matches("\\d+") ? "Form " + base() : base();
        return text + " (" + name + (form.equals(base()) ? "" : ", corrected") + ")";
    }
}
