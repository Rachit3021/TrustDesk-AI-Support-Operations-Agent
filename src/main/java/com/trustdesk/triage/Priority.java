package com.trustdesk.triage;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;
import java.util.stream.Collectors;

/** Declared from lowest to highest, so compareTo gives the order. */
public enum Priority {
    LOW, MEDIUM, HIGH, URGENT;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    /** The higher of the two. Used by safety rules, which may only raise priority. */
    public Priority atLeast(Priority floor) {
        return compareTo(floor) >= 0 ? this : floor;
    }

    public static Optional<Priority> fromWire(String value) {
        return Arrays.stream(values()).filter(p -> p.wire().equalsIgnoreCase(value.strip())).findFirst();
    }

    public static String allowed() {
        return Arrays.stream(values()).map(Priority::wire).collect(Collectors.joining(", "));
    }
}
