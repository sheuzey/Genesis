package com.heuzey.genesis.net;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.List;

/** The shared JSON mapper. Decimals are read as BigDecimal so prices never pass through a double. */
public final class Json {

    public static final JsonMapper MAPPER = JsonMapper.builder()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .build();

    private Json() {
    }

    /** Null if there is no such field, or if it is not a time such as 2026-01-05T15:00:00Z. */
    public static Instant time(JsonNode n, String field) {
        try {
            return Instant.parse(n.path(field).asString(""));
        } catch (DateTimeParseException e) {
            return null;
        }
    }

    /** What is in a list of texts. */
    public static List<String> texts(JsonNode list) {
        return list.valueStream().map(s -> s.asString("")).toList();
    }
}
