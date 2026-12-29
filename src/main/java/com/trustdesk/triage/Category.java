package com.trustdesk.triage;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

public enum Category {
    REFUND, SHIPPING, WARRANTY, BILLING, ACCOUNT_SECURITY, GENERAL;

    /** The lowercase form used in JSON, prompts and the database, e.g. "account_security". */
    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** Exact match on a known value (case-insensitive). Anything else is empty: we never guess. */
    public static Optional<Category> fromWire(String value) {
        return Arrays.stream(values()).filter(c -> c.wire().equalsIgnoreCase(value.strip())).findFirst();
    }

    public static String allowed() {
        return Arrays.stream(values()).map(Category::wire).collect(Collectors.joining(", "));
    }
}
