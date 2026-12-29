package com.trustdesk.ai;

/**
 * The AI call did not produce a usable answer. Messages are safe to show and store:
 * they never contain the API key.
 */
public class AiException extends RuntimeException {

    public enum Kind {
        TIMEOUT,
        RATE_LIMITED,
        PROVIDER_ERROR,
        INVALID_RESPONSE
    }

    private final Kind kind;
    private final String model;
    private final String rawOutput;

    public AiException(Kind kind, String message) {
        this(kind, message, null, null);
    }

    public AiException(Kind kind, String message, String model, String rawOutput) {
        super(message);
        this.kind = kind;
        this.model = model;
        this.rawOutput = rawOutput;
    }

    public Kind kind() {
        return kind;
    }

    /** The model that answered, if we got that far. */
    public String model() {
        return model;
    }

    /** The model's reply text, if there was one (kept in the trace for debugging). */
    public String rawOutput() {
        return rawOutput;
    }
}
