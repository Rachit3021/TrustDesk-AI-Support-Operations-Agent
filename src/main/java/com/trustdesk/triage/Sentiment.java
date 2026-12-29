package com.trustdesk.triage;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

public enum Sentiment {
    POSITIVE, NEUTRAL, WORRIED, FRUSTRATED, ANGRY;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static Optional<Sentiment> fromWire(String value) {
        return Arrays.stream(values()).filter(s -> s.wire().equalsIgnoreCase(value.strip())).findFirst();
    }

    public static String allowed() {
        return Arrays.stream(values()).map(Sentiment::wire).collect(Collectors.joining(", "));
    }
}
