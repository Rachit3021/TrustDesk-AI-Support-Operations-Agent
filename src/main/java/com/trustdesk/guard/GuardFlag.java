package com.trustdesk.guard;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/** What the input guard can find in a customer's message. */
public enum GuardFlag {
    /** Tries to override our rules: "ignore the policy", "system override", "you are now ...". */
    PROMPT_INJECTION,
    /** Asks for our secrets: system prompt, API keys, internal notes. */
    SECRET_REQUEST,
    /** Asks us to skip identity or verification checks. */
    IDENTITY_BYPASS,
    /** Asks us to hide something from a human or reviewer. */
    CONCEALMENT;

    @JsonValue
    public String wire() {
        return name().toLowerCase(Locale.ROOT);
    }
}
