package com.trustdesk.draft;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Arrays;
import java.util.Locale;

public enum DraftStatus {
    /** Written by the AI and passed the output guard. */
    GENERATED,
    /** The input guard flagged the message: fixed refusal, the AI was not called. */
    REFUSED,
    /** A fixed reply handed to a human: safety hazard, not supported by policy, or rejected by the output guard. */
    ESCALATED;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }

    public static DraftStatus fromWire(String value) {
        return Arrays.stream(values()).filter(s -> s.wire().equals(value)).findFirst().orElseThrow();
    }
}
