package com.heuzey.genesis.feed;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Takes web page markup out of a text, if there is any. */
public final class PlainText {

    private static final Pattern ENTITY = Pattern.compile("&(#\\d{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z]{2,8});");
    private static final Map<String, String> NAMES = Map.ofEntries(Map.entry("nbsp", " "), Map.entry("lt", "<"), Map.entry("gt", ">"),
            Map.entry("quot", "\""), Map.entry("apos", "'"), Map.entry("amp", "&"), Map.entry("rsquo", "’"), Map.entry("lsquo", "‘"),
            Map.entry("rdquo", "”"), Map.entry("ldquo", "“"), Map.entry("mdash", "—"), Map.entry("ndash", "–"), Map.entry("hellip", "…"),
            Map.entry("bull", "•"), Map.entry("trade", "™"), Map.entry("reg", "®"), Map.entry("copy", "©"), Map.entry("euro", "€"),
            Map.entry("pound", "£"), Map.entry("eacute", "é"));

    private PlainText() {
    }

    public static String of(String text) {
        String words = text.replaceAll("(?is)<(script|style)\\b.*?</\\1>", "")
                .replaceAll("(?i)</?(p|div|br|tr|li|ul|ol|table|h[1-6])\\b[^>]*>", "\n").replaceAll("</?[a-zA-Z][^>]*>", "");
        return ENTITY.matcher(words).replaceAll(m -> Matcher.quoteReplacement(character(m.group(1), m.group())))
                .replaceAll("[ \\t\\x0B\\f\\r\\u00a0]+", " ").replaceAll(" ?\\n ?", "\n").replaceAll("\\n{3,}", "\n\n").strip();
    }

    /** The same in one line, for a headline. */
    public static String line(String text) {
        return of(text).replace('\n', ' ');
    }

    /** @param whole stays as it is if the name is unknown */
    private static String character(String name, String whole) {
        if (!name.startsWith("#")) {
            return NAMES.getOrDefault(name, whole);
        }
        boolean hex = name.charAt(1) == 'x' || name.charAt(1) == 'X';
        int code = Integer.parseInt(name.substring(hex ? 2 : 1), hex ? 16 : 10);
        return Character.isValidCodePoint(code) && code > 0 ? Character.toString(code) : whole;
    }
}
