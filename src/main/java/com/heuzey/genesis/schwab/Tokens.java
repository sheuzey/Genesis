package com.heuzey.genesis.schwab;

import com.heuzey.genesis.net.Json;
import tools.jackson.databind.JsonNode;

import java.time.Duration;
import java.time.Instant;

/** Schwab tokens. {@code loginAt} is when Steve last logged in, which starts the refresh token's 7 days. */
public record Tokens(String access, String refresh, Instant accessExpires, Instant loginAt) {

    /** VERIFY: from open-source clients, not stated in the token response. */
    public static final Duration REFRESH_LIFETIME = Duration.ofDays(7);

    public Instant loginExpires() {
        return loginAt.plus(REFRESH_LIFETIME);
    }

    String toJson() {
        return Json.MAPPER.createObjectNode()
                .put("access", access)
                .put("refresh", refresh)
                .put("accessExpires", accessExpires.toEpochMilli())
                .put("loginAt", loginAt.toEpochMilli())
                .toString();
    }

    static Tokens fromJson(String json) {
        JsonNode n = Json.MAPPER.readTree(json);
        return new Tokens(n.path("access").asString(), n.path("refresh").asString(),
                Instant.ofEpochMilli(n.path("accessExpires").asLong()),
                Instant.ofEpochMilli(n.path("loginAt").asLong()));
    }

    /** Hides the tokens, so printing this record by accident leaks nothing. */
    @Override
    public String toString() {
        return "Tokens[hidden, accessExpires=" + accessExpires + ", loginExpires=" + loginExpires() + "]";
    }
}
