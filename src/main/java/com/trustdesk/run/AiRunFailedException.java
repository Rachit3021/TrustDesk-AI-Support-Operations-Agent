package com.trustdesk.run;

import com.trustdesk.ai.AiException;

import java.util.UUID;

/**
 * An AI run (triage or draft) didn't get a usable answer.
 * A failed run with this runId has already been saved, and no result or draft was saved.
 */
public class AiRunFailedException extends RuntimeException {

    private final AiException.Kind kind;
    private final UUID runId;
    private final String runType;

    public AiRunFailedException(AiException.Kind kind, UUID runId, String runType, String message) {
        super(message);
        this.kind = kind;
        this.runId = runId;
        this.runType = runType;
    }

    public AiException.Kind kind() {
        return kind;
    }

    public UUID runId() {
        return runId;
    }

    public String runType() {
        return runType;
    }
}
